package app.rebanho.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

val HcJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = false
    coerceInputValues = true
}

/** One 7501 status record: the program's own words (idle, working, done, blocked, error). */
@Serializable
data class Status(
    val state: String,
    val app: String? = null,
    val kind: String? = null,
    val msg: String? = null,
    val progress: Int? = null,
    val title: String? = null,
)

@Serializable
data class Foreground(
    val name: String = "",
    val argv: List<String> = emptyList(),
    val cwd: String = "",
    val pid: Long? = null,
)

/** A herdr-core terminal record (subset the app uses; unknown fields are ignored). */
@Serializable
data class Terminal(
    val address: String,
    val argv: List<String> = emptyList(),
    val cols: Int = 0,
    val rows: Int = 0,
    @SerialName("created_ms") val createdMs: Long = 0,
    val cwd: String = "",
    val name: String? = null,
    val title: String = "",
    val state: String = "live",
    val status: Status? = null,
    @SerialName("status_ms") val statusMs: Long? = null,
    val reported: Boolean = false,
    val labels: Map<String, String> = emptyMap(),
    val foreground: Foreground? = null,
    val turn: Long = 0,
    val reason: String? = null,
    @SerialName("exit_code") val exitCode: Int? = null,
    val parent: String? = null,
    val template: String? = null,
    val keep: Boolean = false,
) {
    val isLive get() = state == "live"
    val statusWord get() = status?.state
    val spaceId get() = labels["herdr.space"]
    val tabId get() = labels["herdr.tab"]

    /** What a person would call it: name, else title, else the foreground program. */
    val displayName: String
        get() = name?.takeIf { it.isNotBlank() }
            ?: status?.title?.takeIf { it.isNotBlank() }
            ?: title.takeIf { it.isNotBlank() && !SHELL_TITLE.matches(it) }
            ?: shellName()
            ?: argv.firstOrNull()
            ?: address

    /** A shell's own `user@host:path` title says nothing: show the program and the folder. */
    private fun shellName(): String? {
        val program = foreground?.name?.takeIf { it.isNotBlank() } ?: argv.firstOrNull()?.substringAfterLast('/')
        val folder = (foreground?.cwd ?: cwd).trimEnd('/').substringAfterLast('/').ifBlank { null }
        return listOfNotNull(program, folder).joinToString(" · ").ifBlank { null }
    }
}

@Serializable
data class CoreInfo(val id: String = "", val name: String = "")

@Serializable
data class HelloResult(
    val core: CoreInfo = CoreInfo(),
    val features: List<String> = emptyList(),
    val framed: Boolean = false,
    val generation: Int = 0,
    val methods: List<String> = emptyList(),
)

@Serializable
data class ListResult(val terminals: List<Terminal> = emptyList())

/** Another computer this core reaches; its terminals show up here as `name/t7`. */
@Serializable
data class MachineView(val name: String = "", val id: String = "", val host: String = "", val state: String = "")

@Serializable
data class MachineListResult(val machines: List<MachineView> = emptyList())

@Serializable
data class SubscribeResult(val seq: Long, val terminals: List<Terminal> = emptyList(), val channel: Long? = null)

@Serializable
data class AttachResult(
    val channel: Long,
    val terminal: Terminal,
    @SerialName("automatic_input") val automaticInput: Boolean = false,
    @SerialName("resize_notifications") val resizeNotifications: Boolean = false,
)

@Serializable
data class PutResult(val bytes: Long, val path: String)

@Serializable
data class PutBeginResult(val transfer: String? = null)

@Serializable
data class DocGetResult(val value: JsonElement? = null, val version: Long = 0)

@Serializable
data class Display(val bg: String? = null, val fg: String? = null, val cursor: String? = null, val cell: List<Int>? = null)

/** A JSON-RPC notification (no id): `event`, `heartbeat`, `missed`. */
data class Notification(val method: String, val params: JsonObject)

/** Herdr.app's own layout, stored by the app in the core document `herdr-app`. */
@Serializable
data class HerdrAppDoc(val spaces: List<Space> = emptyList()) {
    @Serializable
    data class Space(val id: String, val name: String = "", val folder: String = "", val tabs: List<Tab> = emptyList())

    @Serializable
    data class Tab(val id: String, val name: String = "", val root: Node? = null) {
        /** Terminal addresses in layout order. */
        fun terminals(): List<String> = buildList { root?.collect(this) }
    }

    @Serializable
    data class Node(
        val id: String = "",
        val type: String = "",
        val children: List<Node> = emptyList(),
        val content: Content? = null,
    ) {
        fun collect(into: MutableList<String>) {
            content?.terminal?.let { into += it }
            children.forEach { it.collect(into) }
        }
    }

    @Serializable
    data class Content(val terminal: String? = null)
}

private val SHELL_TITLE = Regex("^[^@\\s]+@[^:\\s]+:.*$")

class HcException(val code: Int, override val message: String, val kind: String?, val hint: String?) :
    Exception(if (hint != null) "$message ($hint)" else message)
