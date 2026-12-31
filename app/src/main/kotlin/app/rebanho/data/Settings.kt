package app.rebanho.data

import android.content.Context
import android.os.Build
import app.rebanho.ssh.SshIdentity
import app.rebanho.ssh.SshTarget
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class HostConfig(
    val id: String = newServerId(),
    /** What the person calls it; empty: user@host. */
    val name: String = "",
    val host: String = "",
    val port: Int = 22,
    val user: String = "",
    val command: String = SshTarget.DEFAULT_COMMAND,
    /** Base64 host key accepted on first contact. */
    val pinnedHostKey: String? = null,
    val pinnedFingerprint: String? = null,
) {
    val isComplete get() = host.isNotBlank() && user.isNotBlank()
    val label get() = name.ifBlank { if (user.isNotBlank()) "$user@$host" else host }
    fun target() = SshTarget(host.trim(), port, user.trim(), command.ifBlank { SshTarget.DEFAULT_COMMAND })

    /**
     * Whether the Herdr window on that machine shows this core: a command that picks another
     * session (`HC_SESSION=...`) talks to a core the window doesn't, so new spaces go by labels.
     */
    val windowShowsCore get() = !command.contains("HC_SESSION=")

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("host", host).put("port", port).put("user", user).put("command", command)
        .put("pinnedHostKey", pinnedHostKey ?: JSONObject.NULL).put("pinnedFingerprint", pinnedFingerprint ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject) = HostConfig(
            id = o.optString("id").ifBlank { newServerId() },
            name = o.optString("name"),
            host = o.optString("host"),
            port = o.optInt("port", 22),
            user = o.optString("user"),
            command = o.optString("command").ifBlank { SshTarget.DEFAULT_COMMAND },
            pinnedHostKey = o.optString("pinnedHostKey").takeIf { !o.isNull("pinnedHostKey") && it.isNotBlank() },
            pinnedFingerprint = o.optString("pinnedFingerprint").takeIf { !o.isNull("pinnedFingerprint") && it.isNotBlank() },
        )
    }
}

fun newServerId() = "s" + java.lang.Long.toHexString(System.nanoTime() xor (Math.random() * Long.MAX_VALUE).toLong()).takeLast(8)

/** Small, private storage: the servers, the device key, and a few UI preferences. */
class Settings(private val context: Context) {
    private val prefs = context.getSharedPreferences("rebanho", Context.MODE_PRIVATE)
    private val keyDir = File(context.noBackupFilesDir, "ssh").apply { mkdirs() }

    /** Every saved server, in the order they were added. The first install had one, kept as is. */
    var servers: List<HostConfig>
        get() {
            prefs.getString("servers", null)?.let { raw ->
                return runCatching {
                    val a = JSONArray(raw)
                    (0 until a.length()).map { HostConfig.fromJson(a.getJSONObject(it)) }
                }.getOrDefault(emptyList())
            }
            val legacy = HostConfig(
                id = "s1",
                host = prefs.getString("host", "") ?: "",
                port = prefs.getInt("port", 22),
                user = prefs.getString("user", "") ?: "",
                command = prefs.getString("command", null) ?: SshTarget.DEFAULT_COMMAND,
                pinnedHostKey = prefs.getString("pinnedHostKey", null),
                pinnedFingerprint = prefs.getString("pinnedFingerprint", null),
            )
            val list = if (legacy.host.isNotBlank()) listOf(legacy) else emptyList()
            if (list.isNotEmpty()) { servers = list; activeServer = legacy.id }
            return list
        }
        set(v) {
            val a = JSONArray(); v.forEach { a.put(it.toJson()) }
            prefs.edit().putString("servers", a.toString()).apply()
        }

    var activeServer: String?
        get() = prefs.getString("activeServer", null)
        set(v) = prefs.edit().putString("activeServer", v).apply()

    /** The server the app connects to; setting it saves it (new or edited) and makes it the active one. */
    var host: HostConfig
        get() {
            val all = servers
            return all.firstOrNull { it.id == activeServer } ?: all.firstOrNull() ?: HostConfig(id = activeServer ?: newServerId())
        }
        set(v) {
            val all = servers
            servers = if (all.any { it.id == v.id }) all.map { if (it.id == v.id) v else it } else all + v
            activeServer = v.id
        }

    fun removeServer(id: String) {
        val rest = servers.filterNot { it.id == id }
        servers = rest
        if (activeServer == id) activeServer = rest.firstOrNull()?.id
        prefs.edit().remove("lastTerminal:$id").apply()
        if (lastTerminal?.let(::keyServer) == id) prefs.edit().remove("lastTerminalKey").apply()
    }

    /** The device's Ed25519 key, made once and kept in no-backup app storage. */
    val identity: SshIdentity by lazy {
        val priv = File(keyDir, "id_ed25519")
        val pub = File(keyDir, "id_ed25519.pub")
        if (priv.exists() && pub.exists()) {
            SshIdentity(priv.readBytes(), pub.readBytes())
        } else {
            val made = SshIdentity.generate("rebanho@" + Build.MODEL.replace(' ', '-'))
            priv.writeBytes(made.privateKey)
            pub.writeBytes(made.publicKey)
            priv.setReadable(false, false); priv.setReadable(true, true)
            made
        }
    }

    var fontSize: Int
        get() = prefs.getInt("fontSize", 28)
        set(v) = prefs.edit().putInt("fontSize", v).apply()

    var keepConnected: Boolean
        get() = prefs.getBoolean("keepConnected", true)
        set(v) = prefs.edit().putBoolean("keepConnected", v).apply()

    /** Ask for the fingerprint or the phone's PIN when the app opens. */
    var appLock: Boolean
        get() = prefs.getBoolean("appLock", false)
        set(v) = prefs.edit().putBoolean("appLock", v).apply()

    var immersive: Boolean
        get() = prefs.getBoolean("immersive", false)
        set(v) = prefs.edit().putBoolean("immersive", v).apply()

    /** Where a call's audio goes (voice.AudioMode name): Interno (phone mic and speaker) by default. */
    var voiceAudio: String
        get() = prefs.getString("voiceAudio", "INTERNAL") ?: "INTERNAL"
        set(v) = prefs.edit().putString("voiceAudio", v).apply()

    /** How long a pause ends a voice turn, in ms: 1200 (short), 2000 (normal), 3000 (long). */
    var voicePauseMs: Int
        get() = prefs.getInt("voicePauseMs2", 2_000)
        set(v) = prefs.edit().putInt("voicePauseMs2", v).apply()

    /** The language spoken to the voice mod, `pt` or `en`: pinned, so a short clip can't flip it. */
    var voiceLang: String
        get() = prefs.getString("voiceLang", "pt") ?: "pt"
        set(v) = prefs.edit().putString("voiceLang", v).apply()

    /** The terminal last open, as a [termKey] (computer and address); older installs kept one per server. */
    var lastTerminal: String?
        get() = prefs.getString("lastTerminalKey", null)
            ?: (prefs.getString("lastTerminal:${host.id}", null) ?: prefs.getString("lastTerminal", null).takeIf { host.id == "s1" })
                ?.let { termKey(host.id, it) }
        set(v) = prefs.edit().putString("lastTerminalKey", v).apply()

    /** How often each smart key was used, per program profile: "claude:esc" -> 12. */
    /** Sidebar: whether the spaces tree shows, and the share of height it takes over the agents list. */
    var showSpaces: Boolean
        get() = prefs.getBoolean("showSpaces", true)
        set(v) = prefs.edit().putBoolean("showSpaces", v).apply()

    var spacesSplit: Float
        get() = prefs.getFloat("spacesSplit", 0.5f)
        set(v) = prefs.edit().putFloat("spacesSplit", v).apply()

    /** Two terminals at once: the first one's share of the space, and one above the other or side by side. */
    var besideShare: Float
        get() = prefs.getFloat("besideShare", 0.5f)
        set(v) = prefs.edit().putFloat("besideShare", v).apply()

    var besideStacked: Boolean
        get() = prefs.getBoolean("besideStacked", false)
        set(v) = prefs.edit().putBoolean("besideStacked", v).apply()

    /**
     * Saved prompts, sent from the compose box with one tap. The first read seeds a few in the
     * app's language; after that they're the person's.
     */
    var prompts: List<String>
        get() {
            val raw = prefs.getString("prompts", null) ?: return app.rebanho.L10n.str(app.rebanho.R.string.more_prompt_defaults).split('\n').filter { it.isNotBlank() }
            return runCatching { JSONArray(raw).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
        }
        set(v) = prefs.edit().putString("prompts", JSONArray(v).toString()).apply()

    fun keyUses(profile: String): Map<String, Int> =
        prefs.all.filterKeys { it.startsWith("uses:$profile:") }
            .mapNotNull { (k, v) -> (v as? Int)?.let { k.removePrefix("uses:$profile:") to it } }
            .toMap()

    fun countKeyUse(profile: String, key: String) {
        val k = "uses:$profile:$key"
        prefs.edit().putInt(k, prefs.getInt(k, 0) + 1).apply()
    }
}
