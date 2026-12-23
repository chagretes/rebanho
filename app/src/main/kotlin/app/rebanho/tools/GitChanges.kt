package app.rebanho.tools

import app.rebanho.ssh.SshLink

/** One changed file in the repository, as `git status` sees it, with its size of change. */
data class ChangedFile(
    /** The two status letters (`M `, ` M`, `??`, `A `, ` D`…). */
    val status: String,
    val path: String,
    /** Lines added and removed; -1 for a binary file. */
    val added: Int,
    val removed: Int,
    /** A checksum of its diff: a "reviewed" mark holds while this stays the same. */
    val sum: String,
) {
    val untracked get() = status == "??"
    val deleted get() = 'D' in status
    val isNew get() = untracked || 'A' in status
}

data class RepoState(
    val root: String,
    val branch: String,
    /** Commits behind and ahead of its upstream; null without one. */
    val behind: Int?,
    val ahead: Int?,
    val files: List<ChangedFile>,
)

/**
 * Reads and changes a terminal's git repository on its computer, over SSH: what changed, each
 * file's diff, and discard, commit and push. Everything runs `git` there; nothing is copied here
 * but the text shown.
 */
class GitChanges(private val ssh: SshLink, private val folder: String) {
    class NotARepo : Exception()

    private fun run(script: String, vararg args: String, timeoutMs: Long = 30_000): SshLink.ExecResult {
        val cmd = "sh -c " + SshLink.quote(script) + " sh " + (listOf(folder) + args).joinToString(" ") { SshLink.quote(it) }
        return ssh.exec(cmd, timeoutMs = timeoutMs, maxBytes = 8 * 1024 * 1024)
    }

    fun state(): RepoState {
        val r = run(STATUS)
        val lines = r.text.lines()
        if (lines.firstOrNull()?.startsWith("!") == true) throw NotARepo()
        var root = folder
        var branch = ""
        var behind: Int? = null
        var ahead: Int? = null
        val files = ArrayList<ChangedFile>()
        for (line in lines) {
            val p = line.split('\t')
            when (p[0]) {
                "root" -> root = p.getOrElse(1) { folder }
                "branch" -> branch = p.getOrElse(1) { "" }
                "ab" -> p.getOrNull(1)?.trim()?.split(Regex("\\s+"))?.let { n -> behind = n.getOrNull(0)?.toIntOrNull(); ahead = n.getOrNull(1)?.toIntOrNull() }
                "f" -> if (p.size >= 6) files += ChangedFile(
                    status = p[1], path = p.drop(5).joinToString("\t"),
                    added = p[2].toIntOrNull() ?: -1, removed = p[3].toIntOrNull() ?: -1, sum = p[4],
                )
            }
        }
        return RepoState(root, branch, behind, ahead, files)
    }

    fun diff(f: ChangedFile): String = run(DIFF, f.path, if (f.untracked) "new" else "tracked").text

    fun discard(f: ChangedFile) = check(run(DISCARD, f.path, f.status))

    /** Commits these files only (new and deleted ones too), with [message]; returns git's summary. */
    fun commit(files: List<ChangedFile>, message: String): String =
        check(run(COMMIT, message, *files.map { it.path }.toTypedArray()))

    fun push(): String = check(run(PUSH, timeoutMs = 120_000))

    private fun check(r: SshLink.ExecResult): String {
        val out = (r.text + "\n" + r.err).trim()
        if (r.exit != 0) throw java.io.IOException(out.lines().lastOrNull { it.isNotBlank() } ?: "git: exit ${r.exit}")
        return out
    }

    companion object {
        // Every script starts in the terminal's folder ($1) and moves to the repository's root.
        private const val ENTER = """cd "${'$'}1" 2>/dev/null || { echo '!nofolder'; exit 0; }
root=${'$'}(git rev-parse --show-toplevel 2>/dev/null) || { echo '!norepo'; exit 0; }
cd "${'$'}root"; shift
"""

        private const val STATUS = ENTER + """printf 'root\t%s\n' "${'$'}root"
printf 'branch\t%s\n' "${'$'}(git branch --show-current 2>/dev/null)"
ab=${'$'}(git rev-list --left-right --count '@{u}...HEAD' 2>/dev/null) && printf 'ab\t%s\n' "${'$'}ab"
git -c core.quotepath=off status --porcelain=v1 --untracked-files=all 2>/dev/null | head -n 400 | while IFS= read -r line; do
  st=${'$'}(printf %s "${'$'}line" | cut -c1-2); p=${'$'}(printf %s "${'$'}line" | cut -c4-)
  case "${'$'}p" in *' -> '*) p=${'$'}{p##*' -> '};; esac
  case "${'$'}p" in '"'*'"') p=${'$'}{p#'"'}; p=${'$'}{p%'"'};; esac
  if [ "${'$'}st" = "??" ]; then
    if grep -Iq . "${'$'}p" 2>/dev/null; then a=${'$'}(wc -l < "${'$'}p" | tr -d ' '); else a=-1; fi; r=0
    sum=${'$'}(cksum < "${'$'}p" 2>/dev/null | cut -d' ' -f1)
  else
    set -- ${'$'}(git diff HEAD --numstat -- "${'$'}p" 2>/dev/null | head -n 1); a=${'$'}{1:-0}; r=${'$'}{2:-0}
    sum=${'$'}(git diff HEAD -- "${'$'}p" 2>/dev/null | cksum | cut -d' ' -f1)
  fi
  printf 'f\t%s\t%s\t%s\t%s\t%s\n' "${'$'}st" "${'$'}a" "${'$'}r" "${'$'}sum" "${'$'}p"
done
"""

        private const val DIFF = ENTER + """if [ "${'$'}2" = new ]; then git diff --no-color --no-index -- /dev/null "${'$'}1"; else git diff --no-color HEAD -- "${'$'}1"; fi | head -c 2000000
exit 0
"""

        private const val DISCARD = ENTER + """case "${'$'}2" in
  '??') rm -f -- "${'$'}1" ;;
  A*|*A) git rm -f -q -- "${'$'}1" ;;
  *) git checkout HEAD -- "${'$'}1" ;;
esac
"""

        private const val COMMIT = ENTER + """msg=${'$'}1; shift
git add -A -- "${'$'}@" && git commit -q -m "${'$'}msg" -- "${'$'}@" && git log -1 --oneline
"""

        private const val PUSH = ENTER + """GIT_TERMINAL_PROMPT=0 git push 2>&1
"""
    }
}
