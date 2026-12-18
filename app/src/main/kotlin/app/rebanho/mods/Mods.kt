package app.rebanho.mods

import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.protocol.HcJson
import app.rebanho.ssh.SshLink
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Mobile mods: folders on the Mac under `~/.config/herdr-app/mobile/<name>/`, each a `mod.json`
 * and a program in any language. The app runs the program over SSH with a JSON request on stdin
 * and draws the JSON screen it prints (see `mobile/README.md` on the Mac for the format).
 */
data class ModInfo(
    val name: String,
    val title: String,
    val icon: String,
    val description: String,
    val run: List<String>,
    /** Seconds between automatic refreshes while the mod is on screen; 0 = only on request. */
    val refresh: Int,
    /** `"voice": true`: the mod takes voice turns (audio in, spoken answer out); terminals get a mic. */
    val voice: Boolean = false,
)

/** The mods folder on the Mac: where it is, the kit version written there (null: not set up), the mods. */
data class ModListing(val dir: String, val kit: Int?, val mods: List<ModInfo>)

object ModHost {
    private const val HOME = "\"\${HERDR_APP_HOME:-\$HOME/.config/herdr-app}/mobile\""
    private const val RS = '\u001e'
    private const val US = '\u001f'

    /** Every mod folder with a readable mod.json; broken ones come back with the error as description. */
    fun list(ssh: SshLink): ModListing {
        val cmd = "d=$HOME; printf 'DIR%s\\n' \"\$d\"; cd \"\$d\" 2>/dev/null || exit 0; " +
            "printf 'KIT%s\\n' \"\$(cat .rebanho-kit 2>/dev/null)\"; for f in */mod.json; do [ -f \"\$f\" ] || continue; " +
            "printf '\\036%s\\037' \"\${f%/mod.json}\"; cat \"\$f\"; done"
        val r = ssh.exec(cmd, timeoutMs = 20_000)
        if (r.exit != 0) throw java.io.IOException(r.err.trim().ifBlank { L10n.str(R.string.mods_err_list) })
        val head = r.text.substringBefore(RS).lines()
        val dir = head.firstOrNull { it.startsWith("DIR") }?.removePrefix("DIR") ?: throw java.io.IOException(L10n.str(R.string.mods_err_dir_unknown))
        val kit = head.firstOrNull { it.startsWith("KIT") }?.removePrefix("KIT")?.trim()?.toIntOrNull()
        val mods = r.text.split(RS).drop(1).filter { US in it }.map { chunk ->
            val name = chunk.substringBefore(US)
            val json = chunk.substringAfter(US)
            try {
                val o = HcJson.parseToJsonElement(json).jsonObject
                ModInfo(
                    name = name,
                    title = o.str("title") ?: name,
                    icon = o.str("icon") ?: "▦",
                    description = o.str("description") ?: "",
                    run = (o["run"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        ?: listOf("python3", "-I", "main.py"),
                    refresh = (o["refresh"] as? JsonPrimitive)?.intOrNull ?: 0,
                    voice = (o["voice"] as? JsonPrimitive)?.booleanOrNull ?: false,
                )
            } catch (e: Exception) {
                ModInfo(name, name, "⚠", L10n.str(R.string.mods_err_invalid_json, e.message ?: ""), emptyList(), 0)
            }
        }.sortedBy { it.title.lowercase() }
        return ModListing(dir, kit, mods)
    }

    /**
     * Runs the mod with [request] on stdin and returns the screen it printed. The request gets a
     * `locale` (BCP 47 tag of the app's language) so the mod can answer in the person's language.
     */
    fun call(ssh: SshLink, mod: ModInfo, request: JsonObject, timeoutMs: Long = 300_000): JsonObject {
        if (mod.run.isEmpty()) throw java.io.IOException(mod.description)
        val full = JsonObject(request + ("locale" to JsonPrimitive(L10n.tag())))
        val argv = mod.run.joinToString(" ") { SshLink.quote(it) }
        val inner = "cd $HOME/${SshLink.quote(mod.name)} && REBANHO=1 exec $argv"
        val r = ssh.exec(ssh.loginShell(inner), stdin = full.toString().toByteArray(), timeoutMs = timeoutMs)
        val text = r.text
        // A login shell may print something first: the screen is the last JSON object printed.
        val start = text.lastIndexOf("\n{").let { if (it >= 0) it + 1 else text.indexOf('{') }
        if (start < 0) {
            val why = r.err.trim().lines().lastOrNull { it.isNotBlank() } ?: text.trim().take(300)
            throw java.io.IOException(if (why.isBlank()) L10n.str(R.string.mods_err_no_reply, r.exit) else why)
        }
        return try {
            HcJson.parseToJsonElement(text.substring(start)).jsonObject
        } catch (e: Exception) {
            throw java.io.IOException(L10n.str(R.string.mods_err_bad_reply, e.message?.take(200) ?: ""))
        }
    }
}

fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
fun JsonObject.arr(key: String): List<JsonElement> = (this[key] as? JsonArray) ?: emptyList()
