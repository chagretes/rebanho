package app.rebanho.tools

import app.rebanho.ssh.SshLink

/** A program listening on a TCP port on the computer: something to open in the phone's browser. */
data class Listening(val port: Int, val program: String)

/** Tokens one project used on one day with one model, from Claude Code's own session files. */
data class UsageRow(val project: String, val day: String, val model: String, val input: Long, val output: Long, val cacheWrite: Long, val cacheRead: Long) {
    val total get() = input + output + cacheWrite + cacheRead
}

/** Small reads on a computer, over SSH, for the terminal's tools menu. */
object MachineTools {
    /** Ports in use by the person's own programs (dev servers), lowest first; system ports left out. */
    fun listening(ssh: SshLink): List<Listening> {
        val r = ssh.exec("sh -c " + SshLink.quote(PORTS), timeoutMs = 20_000)
        return parsePorts(r.text)
    }

    fun parsePorts(text: String): List<Listening> = text.lineSequence()
        .mapNotNull { line ->
            val p = line.trim().split(Regex("\\s+"))
            val port = p.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
            if (port < 1024) null else Listening(port, p.getOrElse(1) { "" })
        }
        .distinctBy { it.port }
        .sortedBy { it.port }
        .toList()

    /**
     * Claude Code's token use for the last [days] days, by project, day and model, read from
     * `~/.claude/projects` (the session logs it keeps). Each answer counted once, however many
     * times the log repeats it.
     */
    fun claudeUsage(ssh: SshLink, days: Int = 7): List<UsageRow> {
        val r = ssh.exec("sh -c " + SshLink.quote(USAGE) + " sh " + days, timeoutMs = 60_000)
        return parseUsage(r.text)
    }

    /**
     * Rows come by UTC hour (`2026-12-23T01`); they are added up by the phone's own day, so
     * late-evening use counts for today and not tomorrow.
     */
    fun parseUsage(text: String, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): List<UsageRow> = text.lineSequence()
        .mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 7) null
            else UsageRow(p[0], localDay(p[1], zone), p[2], p[3].toLongOrNull() ?: 0, p[4].toLongOrNull() ?: 0, p[5].toLongOrNull() ?: 0, p[6].toLongOrNull() ?: 0)
        }
        .groupBy { Triple(it.project, it.day, it.model) }
        .map { (_, g) -> g.reduce { a, b -> a.copy(input = a.input + b.input, output = a.output + b.output, cacheWrite = a.cacheWrite + b.cacheWrite, cacheRead = a.cacheRead + b.cacheRead) } }

    private fun localDay(hour: String, zone: java.time.ZoneId): String =
        if (hour.length < 13) hour
        else runCatching { java.time.Instant.parse(hour + ":00:00Z").atZone(zone).toLocalDate().toString() }.getOrDefault(hour.take(10))

    /** Claude Code names a project's folder after its path, every other character turned into `-`. */
    fun projectDir(cwd: String) = cwd.replace(Regex("[^A-Za-z0-9]"), "-")

    // lsof on macOS and most Linux; ss where lsof is missing.
    private const val PORTS = """
if command -v lsof >/dev/null 2>&1; then
  lsof -nP -iTCP -sTCP:LISTEN 2>/dev/null | awk 'NR>1 { n=${'$'}9; sub(/.*:/, "", n); print n, ${'$'}1 }'
elif command -v ss >/dev/null 2>&1; then
  ss -ltnpH 2>/dev/null | awk '{ n=${'$'}4; sub(/.*:/, "", n); p=${'$'}0; if (match(p, /"[^"]+"/)) p=substr(p, RSTART+1, RLENGTH-2); else p=""; print n, p }'
fi
"""

    private const val USAGE = """
dir="${'$'}HOME/.claude/projects"
[ -d "${'$'}dir" ] || exit 0
export LC_ALL=C
find "${'$'}dir" -name '*.jsonl' -mtime -"${'$'}1" -print0 2>/dev/null | xargs -0 grep -H -F '"output_tokens"' 2>/dev/null | awk -v root="${'$'}dir/" '
function num(k,   r) { if (match(${'$'}0, "\"" k "\":[0-9]+")) { r = substr(${'$'}0, RSTART, RLENGTH); sub(/.*:/, "", r); return r + 0 } return 0 }
function str(k,   r) { if (match(${'$'}0, "\"" k "\":\"[^\"]*\"")) { r = substr(${'$'}0, RSTART, RLENGTH); sub(/^"[^"]*":"/, "", r); sub(/"${'$'}/, "", r); return r } return "" }
/"assistant"/ {
  e = index(${'$'}0, ".jsonl:"); if (!e) next
  f = substr(${'$'}0, 1, e + 5); ${'$'}0 = substr(${'$'}0, e + 7)
  id = str("id") str("requestId")
  if (id != "" && (id in seen)) next
  seen[id] = 1
  p = substr(f, length(root) + 1); sub(/\/.*/, "", p)
  k = p "\t" substr(str("timestamp"), 1, 13) "\t" str("model")
  inp[k] += num("input_tokens"); out[k] += num("output_tokens")
  cw[k] += num("cache_creation_input_tokens"); cr[k] += num("cache_read_input_tokens")
}
END { for (k in inp) print k "\t" inp[k] "\t" out[k] "\t" cw[k] "\t" cr[k] }'
"""
}
