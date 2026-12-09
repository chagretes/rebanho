package app.rebanho.protocol

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * The live set of terminals, kept current by applying `events.subscribe` notifications
 * exactly as herdr-core's API README describes.
 */
class FleetState {
    var seq: Long = -1
        private set
    private val byAddress = LinkedHashMap<String, Terminal>()

    val terminals: List<Terminal> get() = byAddress.values.toList()
    operator fun get(address: String) = byAddress[address]

    fun reset(seq: Long, terminals: List<Terminal>) {
        this.seq = seq
        byAddress.clear()
        terminals.forEach { byAddress[it.address] = it }
    }

    /** What changed, so the UI can notify. */
    sealed interface Change {
        data object None : Change
        data object Snapshot : Change
        data object Layout : Change
        data class StatusChanged(val terminal: Terminal, val from: String?, val to: String?) : Change
        data class Updated(val address: String) : Change
    }

    fun apply(n: Notification): Change {
        val params = n.params
        val seq = params["seq"]?.jsonPrimitive?.longOrNull
        when (n.method) {
            "heartbeat" -> return Change.None
            "missed" -> {
                val list = params["terminals"]?.let { decodeList(it) } ?: emptyList()
                reset(seq ?: this.seq, list)
                return Change.Snapshot
            }
            "event" -> {
                if (seq != null) {
                    if (seq <= this.seq) return Change.None
                    this.seq = seq
                }
                val type = params["type"]?.jsonPrimitive?.contentOrNull ?: return Change.None
                val data = params["data"] as? JsonObject ?: JsonObject(emptyMap())
                if (type == "doc") return Change.Layout
                val address = params["terminal"]?.jsonPrimitive?.contentOrNull ?: return Change.None
                return applyEvent(type, address, data)
            }
        }
        return Change.None
    }

    private fun applyEvent(type: String, address: String, data: JsonObject): Change {
        val current = byAddress[address]
        when (type) {
            "created", "restarted" -> {
                byAddress[address] = decode(data) ?: return Change.None
                return Change.Updated(address)
            }
            "removed" -> {
                byAddress.remove(address)
                return Change.Updated(address)
            }
            "labels" -> {
                val record = data["record"]?.let { decode(it) }
                if (record != null) {
                    byAddress[address] = record
                } else if (current != null) {
                    val labels = (data["labels"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.contentOrNull ?: "" } ?: emptyMap()
                    byAddress[address] = current.copy(labels = labels)
                }
                return Change.Updated(address)
            }
        }
        current ?: return Change.None
        val next = when (type) {
            "status" -> {
                val status = data["status"]?.takeUnless { it is JsonNull }?.let {
                    runCatching { HcJson.decodeFromJsonElement(Status.serializer(), it) }.getOrNull()
                }
                val reported = data["reported"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: current.reported
                val statusMs = if (data.containsKey("status_ms")) data["status_ms"]?.jsonPrimitive?.longOrNull ?: current.statusMs else current.statusMs
                val updated = current.copy(status = status, reported = reported, statusMs = statusMs)
                byAddress[address] = updated
                if (current.statusWord != updated.statusWord) {
                    return Change.StatusChanged(updated, current.statusWord, updated.statusWord)
                }
                return Change.Updated(address)
            }
            "title" -> current.copy(title = data["title"]?.jsonPrimitive?.contentOrNull ?: current.title)
            "size" -> current.copy(
                cols = data["cols"]?.jsonPrimitive?.intOrNull ?: current.cols,
                rows = data["rows"]?.jsonPrimitive?.intOrNull ?: current.rows,
            )
            "turn" -> current.copy(turn = data["turn"]?.jsonPrimitive?.longOrNull ?: current.turn)
            "keep" -> current.copy(keep = data["keep"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: current.keep)
            "foreground" -> current.copy(
                foreground = data.takeIf { it.isNotEmpty() }?.let {
                    runCatching { HcJson.decodeFromJsonElement(Foreground.serializer(), it) }.getOrNull()
                }
            )
            "lost" -> current.copy(
                reason = data["reason"]?.jsonPrimitive?.contentOrNull,
                exitCode = data["exit_code"]?.jsonPrimitive?.intOrNull,
                foreground = null,
            )
            "finished" -> current.copy(
                state = "finished",
                reason = data["reason"]?.jsonPrimitive?.contentOrNull,
                exitCode = data["exit_code"]?.jsonPrimitive?.intOrNull,
                foreground = null,
            )
            else -> return Change.None
        }
        byAddress[address] = next
        return Change.Updated(address)
    }

    private fun decode(e: JsonElement): Terminal? =
        runCatching { HcJson.decodeFromJsonElement(Terminal.serializer(), e) }.getOrNull()

    private fun decodeList(e: JsonElement): List<Terminal> =
        runCatching { HcJson.decodeFromJsonElement(kotlinx.serialization.builtins.ListSerializer(Terminal.serializer()), e) }
            .getOrDefault(emptyList())
}

/** What the dashboard shows: Herdr.app's spaces and tabs, with the terminals in each. */
data class SpaceView(val id: String, val name: String, val folder: String, val tabs: List<TabView>) {
    val terminals get() = tabs.flatMap { it.terminals }
    val attention get() = terminals.count { it.needsAttention }
}

data class TabView(val id: String, val name: String, val terminals: List<Terminal>)

val Terminal.needsAttention get() = isLive && (statusWord == "blocked" || statusWord == "error")
val Terminal.isWorking get() = isLive && statusWord == "working"

object FleetLayout {
    const val OTHER_ID = "_other"

    /**
     * Groups live terminals by Herdr.app's layout document when there is one, else by the
     * `herdr.space` / `herdr.tab` labels. Terminals in no space end up in [otherName].
     */
    fun group(terminals: List<Terminal>, doc: HerdrAppDoc?, otherName: String = "Other"): List<SpaceView> {
        val live = terminals.filter { it.isLive }
        val byAddress = live.associateBy { it.address }
        val placed = HashSet<String>()
        val spaces = mutableListOf<SpaceView>()

        doc?.spaces?.forEach { space ->
            val tabs = space.tabs.mapIndexedNotNull { index, tab ->
                val inLayout = tab.terminals().mapNotNull { byAddress[it] }
                val labelled = live.filter { it.tabId == tab.id && it.address !in inLayout.map { t -> t.address } }
                val members = (inLayout + labelled).filter { placed.add(it.address) }
                if (members.isEmpty()) null
                else TabView(tab.id, tabName(tab.name, members, index), members)
            }.toMutableList()
            // Terminals labelled into this space but not in the document yet (a tab just made from the phone).
            live.filter { it.spaceId == space.id && it.address !in placed }
                .groupBy { it.tabId ?: "" }
                .forEach { (tabId, ts) ->
                    ts.forEach { placed += it.address }
                    tabs += TabView(tabId, tabName("", ts, tabs.size), ts)
                }
            if (tabs.isNotEmpty()) {
                spaces += SpaceView(space.id, space.name.ifBlank { space.folder.substringAfterLast('/') }, space.folder, tabs)
            }
        }

        // Labels without a document (or terminals newer than it).
        val rest = live.filter { it.address !in placed }
        rest.groupBy { it.spaceId }.forEach { (spaceId, members) ->
            if (spaceId == null) return@forEach
            val name = members.firstNotNullOfOrNull { it.labels["where"]?.substringBefore(" / ") } ?: spaceId
            val tabs = members.groupBy { it.tabId ?: "" }.entries.mapIndexed { i, (tabId, ts) ->
                TabView(tabId, tabName("", ts, i), ts)
            }
            members.forEach { placed += it.address }
            spaces += SpaceView(spaceId, name, "", tabs)
        }

        val orphans = live.filter { it.address !in placed }
        if (orphans.isNotEmpty()) {
            spaces += SpaceView(OTHER_ID, otherName, "", listOf(TabView(OTHER_ID, otherName, orphans)))
        }
        return spaces
    }

    private fun tabName(name: String, members: List<Terminal>, index: Int): String {
        if (name.isNotBlank()) return name
        members.firstNotNullOfOrNull { it.labels["where"]?.substringAfter(" / ", "")?.takeIf { w -> w.isNotBlank() } }
            ?.let { return it }
        return "${index + 1}"
    }
}
