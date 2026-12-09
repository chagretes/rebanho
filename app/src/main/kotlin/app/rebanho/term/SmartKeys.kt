package app.rebanho.term

import android.view.KeyEvent
import app.rebanho.protocol.Terminal
import com.termux.terminal.KeyHandler

/** Where key presses go: the terminal view, which encodes them for the program's current modes. */
interface KeySink {
    fun key(keyCode: Int, mods: Int = 0)
    fun ctrl(c: Char)
    fun text(s: String)
    fun scroll(rows: Int)
}

/** One button: what it says, and what it types. */
data class SmartKey(
    val id: String,
    val label: String,
    val hint: String = "",
    val emphasis: Boolean = false,
    val repeatable: Boolean = false,
    val press: (KeySink) -> Unit,
)

/** A program the bar knows how to help with. */
enum class Profile(val id: String, val title: String) {
    CLAUDE("claude", "Claude Code"),
    CODEX("codex", "Codex"),
    AGENT("agent", "Agente"),
    VIM("vim", "Vim"),
    PAGER("pager", "Leitor"),
    SHELL("shell", "Shell");

    companion object {
        private val agents = setOf("claude", "claude-code", "codex", "aider", "gemini", "opencode", "amp", "pi", "cursor-agent")
        private val vims = setOf("vim", "nvim", "vi", "hx", "helix", "kak", "nano", "micro")
        private val pagers = setOf("less", "man", "more", "most", "tig", "htop", "top", "btop", "k9s", "lazygit")

        fun of(t: Terminal?): Profile {
            if (t == null) return SHELL
            val app = t.status?.app?.lowercase().orEmpty()
            val fg = t.foreground?.name?.lowercase()?.substringAfterLast('/').orEmpty()
            val argv0 = t.argv.firstOrNull()?.lowercase()?.substringAfterLast('/').orEmpty()
            return when {
                app.startsWith("claude") || fg == "claude" || argv0 == "claude" -> CLAUDE
                app.startsWith("codex") || fg == "codex" || argv0 == "codex" -> CODEX
                app.isNotEmpty() || fg in agents -> AGENT
                fg in vims -> VIM
                fg in pagers -> PAGER
                else -> SHELL
            }
        }
    }
}

object SmartKeys {
    // ---- building blocks ----
    private fun k(id: String, label: String, hint: String = "", repeat: Boolean = false, code: Int, mods: Int = 0) =
        SmartKey(id, label, hint, repeatable = repeat) { it.key(code, mods) }

    private fun ctrl(c: Char, hint: String = "") =
        SmartKey("ctrl_$c", "^${c.uppercaseChar()}", hint) { it.ctrl(c) }

    private fun txt(id: String, label: String, text: String, hint: String = "", emphasis: Boolean = false) =
        SmartKey(id, label, hint, emphasis) { it.text(text) }

    val esc = k("esc", "Esc", "escape", code = KeyEvent.KEYCODE_ESCAPE)
    val tab = k("tab", "Tab", code = KeyEvent.KEYCODE_TAB)
    val shiftTab = k("shift_tab", "⇧Tab", "modo / voltar campo", code = KeyEvent.KEYCODE_TAB, mods = KeyHandler.KEYMOD_SHIFT)
    val enter = k("enter", "⏎", "enter", code = KeyEvent.KEYCODE_ENTER)
    val up = k("up", "↑", repeat = true, code = KeyEvent.KEYCODE_DPAD_UP)
    val down = k("down", "↓", repeat = true, code = KeyEvent.KEYCODE_DPAD_DOWN)
    val left = k("left", "←", repeat = true, code = KeyEvent.KEYCODE_DPAD_LEFT)
    val right = k("right", "→", repeat = true, code = KeyEvent.KEYCODE_DPAD_RIGHT)
    val pgUp = k("pgup", "PgUp", repeat = true, code = KeyEvent.KEYCODE_PAGE_UP)
    val pgDn = k("pgdn", "PgDn", repeat = true, code = KeyEvent.KEYCODE_PAGE_DOWN)
    val home = k("home", "Home", code = KeyEvent.KEYCODE_MOVE_HOME)
    val end = k("end", "End", code = KeyEvent.KEYCODE_MOVE_END)
    val backspace = k("bksp", "⌫", repeat = true, code = KeyEvent.KEYCODE_DEL)
    val ctrlC = ctrl('c', "interromper")
    val escEsc = SmartKey("esc_esc", "Esc²", "voltar / editar mensagem anterior") {
        it.key(KeyEvent.KEYCODE_ESCAPE); it.key(KeyEvent.KEYCODE_ESCAPE)
    }

    /** Always there, in this order: the keys a phone keyboard lacks. */
    val base = listOf(esc, tab, up, down, left, right)

    private fun contextFor(profile: Profile): List<SmartKey> = when (profile) {
        Profile.CLAUDE -> listOf(
            shiftTab.copy(hint = "trocar modo (plan / auto-accept)"),
            escEsc, ctrlC, enter,
            txt("slash", "/", "/", "comandos"),
            txt("at", "@", "@", "mencionar arquivo"),
            txt("bang", "!", "!", "modo bash"),
            ctrl('o', "transcript detalhado"),
            ctrl('t', "lista de tarefas"),
            ctrl('r', "buscar no histórico"),
            ctrl('l', "limpar tela"),
            ctrl('j', "nova linha"),
            pgUp, pgDn, backspace,
        )
        Profile.CODEX -> listOf(
            ctrlC, enter, escEsc, shiftTab,
            txt("slash", "/", "/", "comandos"),
            txt("at", "@", "@", "arquivo"),
            ctrl('j', "nova linha"),
            ctrl('t', "transcript"),
            pgUp, pgDn, backspace,
        )
        Profile.AGENT -> listOf(ctrlC, enter, shiftTab, escEsc, txt("slash", "/", "/"), ctrl('j', "nova linha"), pgUp, pgDn, backspace)
        Profile.VIM -> listOf(
            txt("vim_w", ":w", ":w\r", "salvar"),
            txt("vim_q", ":q", ":q\r", "sair"),
            txt("vim_wq", ":wq", ":wq\r", "salvar e sair"),
            txt("vim_qa", ":q!", ":q!\r", "sair sem salvar"),
            txt("vim_i", "i", "i", "inserir"),
            txt("vim_u", "u", "u", "desfazer"),
            ctrl('r', "refazer"),
            txt("slash", "/", "/", "buscar"),
            txt("vim_gg", "gg", "gg", "início"),
            txt("vim_G", "G", "G", "fim"),
            ctrl('d', "meia página ↓"),
            ctrl('u', "meia página ↑"),
            backspace,
        )
        Profile.PAGER -> listOf(
            txt("q", "q", "q", "sair"),
            txt("space", "Espaço", " ", "página ↓"),
            txt("b", "b", "b", "página ↑"),
            txt("slash", "/", "/", "buscar"),
            txt("n", "n", "n", "próximo"),
            txt("N", "N", "N", "anterior"),
            txt("g", "g", "g", "início"),
            txt("G", "G", "G", "fim"),
            pgUp, pgDn, ctrlC,
        )
        Profile.SHELL -> listOf(
            ctrlC, enter,
            ctrl('r', "buscar no histórico"),
            ctrl('l', "limpar"),
            ctrl('d', "sair / EOF"),
            ctrl('z', "suspender"),
            ctrl('a', "início da linha"),
            ctrl('e', "fim da linha"),
            ctrl('w', "apagar palavra"),
            txt("pipe", "|", "|"), txt("tilde", "~", "~"), txt("slash", "/", "/"), txt("dash", "-", "-"),
            pgUp, pgDn, home, end, backspace,
        )
    }

    /**
     * Context keys for this terminal right now. A blocked agent's answers come first; the rest
     * follow how often you used them in this kind of program.
     */
    fun contextKeys(t: Terminal?, uses: Map<String, Int>): List<SmartKey> {
        val profile = Profile.of(t)
        val keys = contextFor(profile)
        val urgent = mutableListOf<SmartKey>()
        val status = t?.status
        if (status?.state == "blocked" && profile in setOf(Profile.CLAUDE, Profile.CODEX, Profile.AGENT)) {
            if (profile == Profile.CODEX) {
                urgent += txt("ans_y", "y sim", "y", emphasis = true)
                urgent += txt("ans_a", "a sempre", "a", emphasis = true)
                urgent += txt("ans_n", "n não", "n", emphasis = true)
            } else {
                urgent += txt("ans_1", "1 sim", "1", "aprovar", emphasis = true)
                urgent += txt("ans_2", "2 sempre", "2", "aprovar e não perguntar de novo", emphasis = true)
                urgent += txt("ans_3", "3 não", "3", "recusar e dizer o que fazer", emphasis = true)
            }
            urgent += enter.copy(emphasis = true)
        }
        // Stable sort: unused keys keep the curated order.
        val ranked = keys.withIndex()
            .sortedWith(compareByDescending<IndexedValue<SmartKey>> { uses[it.value.id] ?: 0 }.thenBy { it.index })
            .map { it.value }
            .filter { k -> urgent.none { it.id == k.id } }
        return urgent + ranked
    }
}
