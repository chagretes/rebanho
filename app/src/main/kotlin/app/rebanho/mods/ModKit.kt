package app.rebanho.mods

import android.content.Context
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.protocol.HcApi
import app.rebanho.ssh.SshLink

/**
 * What the app puts on a Mac so anyone can make mobile mods: the guide for agents (AGENTS.md, and
 * CLAUDE.md pointing at it), a README, an example mod, and the blank template. Shipped in the APK
 * (assets `modkit/`, `modtemplate/`); a newer app refreshes the guide but never touches the mods.
 */
object ModKit {
    /** Bump when anything in assets/modkit changes: Macs with an older kit get the new guide. */
    const val VERSION = 2
    private val DOCS = listOf("README.md", "AGENTS.md", "CLAUDE.md")

    /** Agents that can be started with a task, and how. */
    private val AGENTS = linkedMapOf<String, (String) -> List<String>>(
        "claude" to { task -> listOf("claude", task) },
        "codex" to { task -> listOf("codex", task) },
        "gemini" to { task -> listOf("gemini", "-i", task) },
    )

    private fun asset(context: Context, path: String) = context.assets.open(path).use { it.readBytes() }

    private fun write(ssh: SshLink, path: String, bytes: ByteArray) {
        val q = SshLink.quote(path)
        val r = ssh.exec("mkdir -p \"\$(dirname $q)\" && cat > $q", stdin = bytes, timeoutMs = 20_000)
        if (r.exit != 0) throw java.io.IOException(r.err.trim().ifBlank { L10n.str(R.string.mods_err_write, path) })
    }

    /** Writes the guide into [dir] (and the example mod, the first time), then the kit version. */
    fun install(ssh: SshLink, context: Context, dir: String, withExample: Boolean) {
        DOCS.forEach { write(ssh, "$dir/$it", asset(context, "modkit/$it")) }
        if (withExample) {
            val exists = ssh.exec("[ -e ${SshLink.quote("$dir/exemplo")} ]").exit == 0
            if (!exists) context.assets.list("modkit/exemplo")?.forEach { f ->
                write(ssh, "$dir/exemplo/$f", asset(context, "modkit/exemplo/$f"))
            }
        }
        write(ssh, "$dir/.rebanho-kit", "$VERSION\n".toByteArray())
    }

    /** A folder name from what the person typed: "Build do Android" → "build-do-android". */
    fun slug(name: String): String =
        java.text.Normalizer.normalize(name.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifBlank { "mod" }

    fun exists(ssh: SshLink, dir: String, slug: String) = ssh.exec("[ -e ${SshLink.quote("$dir/$slug")} ]").exit == 0

    /** The blank template as [slug], with the title, icon and description filled in. */
    fun createBlank(ssh: SshLink, context: Context, dir: String, slug: String, title: String, description: String) {
        // Safe inside both JSON and Python string literals.
        fun clean(s: String) = s.replace(Regex("\\s+"), " ").replace("\\", "").replace("\"", "'").trim()
        context.assets.list("modtemplate")?.forEach { f ->
            val text = asset(context, "modtemplate/$f").toString(Charsets.UTF_8)
                .replace("{{TITLE}}", clean(title))
                .replace("{{DESCRIPTION}}", clean(description).ifBlank { L10n.str(R.string.mods_blank_description) })
                .replace("{{ICON}}", "✨")
            write(ssh, "$dir/$slug/$f", text.toByteArray())
        }
    }

    /** The agents installed on the Mac, in order of preference. */
    fun agents(ssh: SshLink): List<String> {
        val names = AGENTS.keys.joinToString(" ")
        val r = ssh.exec(ssh.loginShell("for a in $names; do command -v \$a >/dev/null 2>&1 && echo \$a; done"), timeoutMs = 20_000)
        val found = r.text.lines().map { it.trim() }.toSet()
        return AGENTS.keys.filter { it in found }
    }

    /** Starts [agent] in the mods folder with [task]; returns the new terminal's address. */
    suspend fun launch(api: HcApi, dir: String, agent: String, task: String, name: String): String {
        val argv = AGENTS[agent]?.invoke(task) ?: throw IllegalArgumentException(agent)
        // The core link writes to the SSH socket: never from the main thread.
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { api.run(argv, cwd = dir, name = name).address }
    }

    /** The language mods should be written in, by name in English ("Portuguese"), for the agent. */
    private fun language(): String =
        L10n.locale().getDisplayLanguage(java.util.Locale.ENGLISH).ifBlank { "English" }

    private fun languageNote() =
        "Write the text the person sees in the mod in ${language()} (the app's language). " +
            "If it is easy, also follow the request's `locale` field (see AGENTS.md) so the mod can answer in other languages, falling back to English."

    fun createTask(slug: String, title: String, description: String) =
        "Create a Rebanho mobile mod in the folder `$slug/` here (show it as \"$title\").\n\n" +
            "What it should do, in the person's own words:\n$description\n\n" +
            "Read AGENTS.md in this folder first and follow it; the example in `exemplo/` uses every part of the format. " +
            languageNote() + " When it works, run the checks from AGENTS.md and tell me."

    fun editTask(slug: String, request: String) =
        "Change the Rebanho mobile mod in the folder `$slug/` here.\n\n" +
            "What to change, in the person's own words:\n$request\n\n" +
            "Read AGENTS.md in this folder first and follow it. Write new text the person sees in ${language()} (the app's language); " +
            "if the mod already answers in the language of the request's `locale` field (see AGENTS.md), keep that working. " +
            "When it works, run the checks from AGENTS.md and tell me."
}
