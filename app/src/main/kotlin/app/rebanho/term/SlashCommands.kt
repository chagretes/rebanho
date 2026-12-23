package app.rebanho.term

import app.rebanho.protocol.HcApi
import app.rebanho.protocol.Terminal

/** A `/command` an agent takes, with what it does when known. */
data class SlashCommand(val name: String, val description: String = "")

/**
 * The commands offered while typing `/` to an agent: the program's own, then the person's (Claude
 * Code's `.claude/commands` and skills, at home and in the project; Codex's prompts), read from
 * the computer once per folder.
 */
object SlashCommands {
    private val claude = listOf(
        "add-dir", "agents", "clear", "compact", "config", "context", "cost", "doctor", "exit", "export", "help", "hooks",
        "init", "login", "logout", "mcp", "memory", "model", "permissions", "plugin", "pr-comments", "release-notes", "resume",
        "review", "rewind", "security-review", "status", "statusline", "todos", "usage", "vim",
    ).map { SlashCommand("/$it") }

    private val codex = listOf(
        "approvals", "compact", "diff", "init", "logout", "mcp", "mention", "model", "new", "quit", "review", "status",
    ).map { SlashCommand("/$it") }

    private val cache = HashMap<String, List<SlashCommand>>()

    fun builtIn(profile: Profile) = when (profile) {
        Profile.CLAUDE -> claude
        Profile.CODEX -> codex
        else -> emptyList()
    }

    /** Commands and skills found on the computer for this terminal's folder (cached; empty on failure). */
    suspend fun custom(api: HcApi, machine: String, t: Terminal): List<SlashCommand> {
        val cwd = t.foreground?.cwd?.ifBlank { null } ?: t.cwd
        val key = "$machine:$cwd"
        cache[key]?.let { return it }
        val out = runCatching { api.exec(listOf("sh", "-c", SCRIPT, "sh", cwd), 15) }.getOrNull() ?: return emptyList()
        val found = parse(out.stdout)
        cache[key] = found
        return found
    }

    fun parse(text: String): List<SlashCommand> = text.lineSequence()
        .mapNotNull { line ->
            val name = line.substringBefore('\t').trim()
            if (!name.startsWith("/") || name.length < 2) null
            else SlashCommand(name, line.substringAfter('\t', "").trim().trim('"', '\'').takeUnless { it in YAML_BLOCKS }.orEmpty())
        }
        .distinctBy { it.name }
        .toList()

    /** What matches [typed] (`/co`): the ones that start that way, then the ones that contain it. */
    fun matches(typed: String, all: List<SlashCommand>): List<SlashCommand> {
        val q = typed.lowercase()
        val starts = all.filter { it.name.lowercase().startsWith(q) }
        return starts + all.filter { it !in starts && it.name.lowercase().contains(q.removePrefix("/")) }
    }

    /** A YAML block marker where the description starts on the next line: nothing to show. */
    private val YAML_BLOCKS = setOf(">", ">-", ">+", "|", "|-", "|+")

    private const val SCRIPT = """
cwd="${'$'}1"
desc() { sed -n 's/^description:[[:space:]]*//p' "${'$'}1" 2>/dev/null | head -n 1; }
for d in "${'$'}cwd/.claude/commands" "${'$'}HOME/.claude/commands"; do
  [ -d "${'$'}d" ] || continue
  find "${'$'}d" -name '*.md' 2>/dev/null | while IFS= read -r f; do
    n=${'$'}{f#"${'$'}d"/}; n=${'$'}{n%.md}
    printf '/%s\t%s\n' "${'$'}(printf %s "${'$'}n" | tr / :)" "${'$'}(desc "${'$'}f")"
  done
done
for d in "${'$'}cwd/.claude/skills" "${'$'}HOME/.claude/skills"; do
  for f in "${'$'}d"/*/SKILL.md; do
    [ -f "${'$'}f" ] || continue
    printf '/%s\t%s\n' "${'$'}(basename "${'$'}(dirname "${'$'}f")")" "${'$'}(desc "${'$'}f")"
  done
done
for f in "${'$'}HOME/.codex/prompts"/*.md; do
  [ -f "${'$'}f" ] || continue
  n=${'$'}(basename "${'$'}f" .md)
  printf '/prompts:%s\t%s\n' "${'$'}n" "${'$'}(desc "${'$'}f")"
done
"""
}
