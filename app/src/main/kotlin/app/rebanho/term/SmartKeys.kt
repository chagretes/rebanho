package app.rebanho.term

import android.view.KeyEvent
import androidx.annotation.StringRes
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.protocol.Terminal
import com.termux.terminal.KeyHandler

/** Where key presses go: the terminal view, which encodes them for the program's current modes. */
interface KeySink {
    fun key(keyCode: Int, mods: Int = 0)
    fun ctrl(c: Char)
    fun text(s: String)
    fun scroll(rows: Int)
}

/**
 * One button: what it says, and what it types. Label and hint are resolved when read, so a
 * language change applies to keys built earlier; literal key names stay as they are.
 */
data class SmartKey(
    val id: String,
    private val labelOf: () -> String,
    private val hintOf: () -> String = { "" },
    val emphasis: Boolean = false,
    val repeatable: Boolean = false,
    val press: (KeySink) -> Unit,
) {
    constructor(
        id: String,
        label: String,
        hint: String = "",
        emphasis: Boolean = false,
        repeatable: Boolean = false,
        press: (KeySink) -> Unit,
    ) : this(id, { label }, { hint }, emphasis, repeatable, press)

    val label: String get() = labelOf()
    val hint: String get() = hintOf()
}

/** A program the bar knows how to help with. Title is a fixed name, or a word resolved when read. */
enum class Profile(val id: String, private val fixedTitle: String?, @StringRes private val titleRes: Int = 0) {
    CLAUDE("claude", "Claude Code"),
    CODEX("codex", "Codex"),
    AGENT("agent", null, R.string.core_profile_agent),
    VIM("vim", "Vim"),
    PAGER("pager", null, R.string.core_profile_pager),
    SHELL("shell", "Shell");

    val title: String get() = fixedTitle ?: L10n.str(titleRes)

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
    private val none: () -> String = { "" }
    private fun res(@StringRes id: Int): () -> String {
        if (id == 0) return none
        return { L10n.str(id) }
    }

    private fun k(id: String, label: String, @StringRes hint: Int = 0, repeat: Boolean = false, code: Int, mods: Int = 0) =
        SmartKey(id, { label }, res(hint), repeatable = repeat) { it.key(code, mods) }

    private fun ctrl(c: Char, @StringRes hint: Int = 0) =
        SmartKey("ctrl_$c", { "^${c.uppercaseChar()}" }, res(hint)) { it.ctrl(c) }

    private fun txt(id: String, label: String, text: String, @StringRes hint: Int = 0, emphasis: Boolean = false) =
        SmartKey(id, { label }, res(hint), emphasis) { it.text(text) }

    /** An agent's answer: the key it types, then a translated word ("1 yes"). The typed text never changes. */
    private fun answer(id: String, typed: String, @StringRes word: Int, @StringRes hint: Int = 0) =
        SmartKey(id, { "$typed ${L10n.str(word)}" }, res(hint), emphasis = true) { it.text(typed) }

    val esc = SmartKey("esc", { "Esc" }, { "escape" }) { it.key(KeyEvent.KEYCODE_ESCAPE) }
    val tab = k("tab", "Tab", code = KeyEvent.KEYCODE_TAB)
    val shiftTab = k("shift_tab", "⇧Tab", R.string.core_hint_mode_prev_field, code = KeyEvent.KEYCODE_TAB, mods = KeyHandler.KEYMOD_SHIFT)
    val enter = SmartKey("enter", { "⏎" }, { "enter" }) { it.key(KeyEvent.KEYCODE_ENTER) }
    val up = k("up", "↑", repeat = true, code = KeyEvent.KEYCODE_DPAD_UP)
    val down = k("down", "↓", repeat = true, code = KeyEvent.KEYCODE_DPAD_DOWN)
    val left = k("left", "←", repeat = true, code = KeyEvent.KEYCODE_DPAD_LEFT)
    val right = k("right", "→", repeat = true, code = KeyEvent.KEYCODE_DPAD_RIGHT)
    val pgUp = k("pgup", "PgUp", repeat = true, code = KeyEvent.KEYCODE_PAGE_UP)
    val pgDn = k("pgdn", "PgDn", repeat = true, code = KeyEvent.KEYCODE_PAGE_DOWN)
    val home = k("home", "Home", code = KeyEvent.KEYCODE_MOVE_HOME)
    val end = k("end", "End", code = KeyEvent.KEYCODE_MOVE_END)
    val backspace = k("bksp", "⌫", repeat = true, code = KeyEvent.KEYCODE_DEL)
    val ctrlC = ctrl('c', R.string.core_hint_interrupt)
    val escEsc = SmartKey("esc_esc", { "Esc²" }, res(R.string.core_hint_back_edit_previous)) {
        it.key(KeyEvent.KEYCODE_ESCAPE); it.key(KeyEvent.KEYCODE_ESCAPE)
    }

    /** Always there, in this order: the keys a phone keyboard lacks. */
    val base = listOf(esc, tab, up, down, left, right)

    private fun contextFor(profile: Profile): List<SmartKey> = when (profile) {
        Profile.CLAUDE -> listOf(
            shiftTab.copy(hintOf = res(R.string.core_hint_switch_mode)),
            escEsc, ctrlC, enter,
            txt("slash", "/", "/", R.string.core_hint_commands),
            txt("at", "@", "@", R.string.core_hint_mention_file),
            txt("bang", "!", "!", R.string.core_hint_bash_mode),
            ctrl('o', R.string.core_hint_verbose_transcript),
            ctrl('t', R.string.core_hint_task_list),
            ctrl('r', R.string.core_hint_search_history),
            ctrl('l', R.string.core_hint_clear_screen),
            ctrl('j', R.string.core_hint_new_line),
            pgUp, pgDn, backspace,
        )
        Profile.CODEX -> listOf(
            ctrlC, enter, escEsc, shiftTab,
            txt("slash", "/", "/", R.string.core_hint_commands),
            txt("at", "@", "@", R.string.core_hint_file),
            ctrl('j', R.string.core_hint_new_line),
            ctrl('t', R.string.core_hint_transcript),
            pgUp, pgDn, backspace,
        )
        Profile.AGENT -> listOf(ctrlC, enter, shiftTab, escEsc, txt("slash", "/", "/"), ctrl('j', R.string.core_hint_new_line), pgUp, pgDn, backspace)
        Profile.VIM -> listOf(
            txt("vim_w", ":w", ":w\r", R.string.core_hint_save),
            txt("vim_q", ":q", ":q\r", R.string.core_hint_quit),
            txt("vim_wq", ":wq", ":wq\r", R.string.core_hint_save_quit),
            txt("vim_qa", ":q!", ":q!\r", R.string.core_hint_quit_no_save),
            txt("vim_i", "i", "i", R.string.core_hint_insert),
            txt("vim_u", "u", "u", R.string.core_hint_undo),
            ctrl('r', R.string.core_hint_redo),
            txt("slash", "/", "/", R.string.core_hint_search),
            txt("vim_gg", "gg", "gg", R.string.core_hint_top),
            txt("vim_G", "G", "G", R.string.core_hint_bottom),
            ctrl('d', R.string.core_hint_half_page_down),
            ctrl('u', R.string.core_hint_half_page_up),
            backspace,
        )
        Profile.PAGER -> listOf(
            txt("q", "q", "q", R.string.core_hint_quit),
            SmartKey("space", res(R.string.core_key_space), res(R.string.core_hint_page_down)) { it.text(" ") },
            txt("b", "b", "b", R.string.core_hint_page_up),
            txt("slash", "/", "/", R.string.core_hint_search),
            txt("n", "n", "n", R.string.core_hint_next),
            txt("N", "N", "N", R.string.core_hint_previous),
            txt("g", "g", "g", R.string.core_hint_top),
            txt("G", "G", "G", R.string.core_hint_bottom),
            pgUp, pgDn, ctrlC,
        )
        Profile.SHELL -> listOf(
            ctrlC, enter,
            ctrl('r', R.string.core_hint_search_history),
            ctrl('l', R.string.core_hint_clear),
            ctrl('d', R.string.core_hint_quit_eof),
            ctrl('z', R.string.core_hint_suspend),
            ctrl('a', R.string.core_hint_line_start),
            ctrl('e', R.string.core_hint_line_end),
            ctrl('w', R.string.core_hint_delete_word),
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
                urgent += answer("ans_y", "y", R.string.core_answer_yes)
                urgent += answer("ans_a", "a", R.string.core_answer_always)
                urgent += answer("ans_n", "n", R.string.core_answer_no)
            } else {
                urgent += answer("ans_1", "1", R.string.core_answer_yes, R.string.core_hint_approve)
                urgent += answer("ans_2", "2", R.string.core_answer_always, R.string.core_hint_approve_always)
                urgent += answer("ans_3", "3", R.string.core_answer_no, R.string.core_hint_decline_explain)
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
