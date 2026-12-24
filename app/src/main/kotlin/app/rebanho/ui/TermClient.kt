package app.rebanho.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.protocol.LinkFinder
import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

/** Sticky Ctrl/Alt from the key bar: one tap = next key, two taps = locked. */
class Modifiers {
    enum class Mode { OFF, ONCE, LOCKED }

    var ctrl = Mode.OFF
    var alt = Mode.OFF
    var onChange: () -> Unit = {}

    fun tapCtrl() { ctrl = next(ctrl); onChange() }
    fun tapAlt() { alt = next(alt); onChange() }

    private fun next(m: Mode) = when (m) {
        Mode.OFF -> Mode.ONCE
        Mode.ONCE -> Mode.LOCKED
        Mode.LOCKED -> Mode.OFF
    }

    /** Reading a ONCE modifier uses it up. */
    fun readCtrl(): Boolean = consume(ctrl).also { if (ctrl == Mode.ONCE) { ctrl = Mode.OFF; onChange() } }
    fun readAlt(): Boolean = consume(alt).also { if (alt == Mode.ONCE) { alt = Mode.OFF; onChange() } }
    private fun consume(m: Mode) = m != Mode.OFF
}

/** The glue Termux's view and session expect: clipboard, bell, zoom, keyboard. */
class TermClient(
    private val context: Context,
    private val modifiers: Modifiers,
    private val onFontSize: (Int) -> Unit,
    private val fontSize: () -> Int,
    /** A tapped image path on the Mac (absolute, ~/ or relative to the terminal's folder). */
    private val onOpenImage: (String) -> Unit = {},
) : TerminalSessionClient, TerminalViewClient {
    var view: TerminalView? = null
    private var scaleAccum = 1f

    private val screenMaySleep = Runnable { view?.keepScreenOn = false }
    private var awakeAt = 0L

    /**
     * Something happened in the terminal (output, or typing, which echoes): keep the screen on for
     * [AWAKE_MS] more, so an agent at work can be watched. A terminal left quiet goes back to the
     * phone's own screen timeout.
     */
    fun awake() {
        val v = view ?: return
        val now = android.os.SystemClock.uptimeMillis()
        if (v.keepScreenOn && now - awakeAt < 5_000) return
        awakeAt = now
        v.keepScreenOn = true
        v.removeCallbacks(screenMaySleep)
        v.postDelayed(screenMaySleep, AWAKE_MS)
    }

    // --- session ---
    override fun onTextChanged(changedSession: TerminalSession) {
        view?.onScreenUpdated()
        awake()
    }
    override fun onTitleChanged(changedSession: TerminalSession) {}
    override fun onSessionFinished(finishedSession: TerminalSession) { view?.invalidate() }
    override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
        if (text != null) copy(context, "terminal", text)
    }
    override fun onPasteTextFromClipboard(session: TerminalSession?) {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return
        val text = clip.getItemAt(0)?.coerceToText(context)?.toString() ?: return
        session?.emulator?.paste(text)
    }
    override fun onBell(session: TerminalSession) {
        val v = context.getSystemService(Vibrator::class.java) ?: return
        v.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
    }
    override fun onColorsChanged(session: TerminalSession) { view?.invalidate() }
    override fun onTerminalCursorStateChange(state: Boolean) {}
    override fun getTerminalCursorStyle(): Int? = Looks.current.cursor

    // --- view ---
    override fun onScale(scale: Float): Float {
        // Pinch to zoom: settle into whole font sizes.
        scaleAccum *= scale
        if (scaleAccum > 1.08f || scaleAccum < 0.92f) {
            val next = (fontSize() + if (scaleAccum > 1f) 2 else -2).coerceIn(14, 64)
            scaleAccum = 1f
            onFontSize(next)
        }
        return 1f
    }

    override fun onSingleTapUp(e: MotionEvent) {
        val v = view ?: return
        // S Pen side button + tap = Esc: the quickest way to stop an agent with the pen.
        if (e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS && (e.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0) {
            v.handleKeyCode(KeyEvent.KEYCODE_ESCAPE, 0)
            return
        }
        // A link under the finger opens in the phone's browser, like the official app.
        linkAt(v, e)?.let { if (openLink(it)) return }
        // An image path (a screenshot an agent saved, say) opens in a viewer, read from the Mac.
        imagePathAt(v, e)?.let { onOpenImage(it); return }
        v.requestFocus()
        context.getSystemService(InputMethodManager::class.java).showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
    }

    /** The OSC 8 target under the tap, else a plain URL written there (wrapped rows joined). */
    private fun linkAt(v: TerminalView, e: MotionEvent): String? {
        val screen = v.mEmulator?.screen ?: return null
        val (col, row) = v.getColumnAndRow(e, true).let { it[0] to it[1] }
        screen.getLinkAt(row, col)?.let { return it }
        return logicalLine(v, row) { rows, index -> LinkFinder.at(rows, index, col) }
    }

    private fun imagePathAt(v: TerminalView, e: MotionEvent): String? {
        val (col, row) = v.getColumnAndRow(e, true).let { it[0] to it[1] }
        return logicalLine(v, row) { rows, index -> LinkFinder.imagePathAt(rows, index, col) }
    }

    /** The screen rows of the logical line holding [row], and the index of [row] among them. */
    private fun <T> logicalLine(v: TerminalView, row: Int, find: (List<String>, Int) -> T?): T? {
        val screen = v.mEmulator?.screen ?: return null
        // A row continues into the next when the emulator wrapped it, or when it is full to the last
        // column: herdr's first paint sends wrapped lines as separate rows, without the wrap mark.
        fun continues(r: Int) = screen.getLineWrap(r) || screen.getRowText(r).lastOrNull()?.let { it != ' ' } == true
        val top = -screen.activeTranscriptRows
        val bottom = v.mEmulator.mRows - 1
        var first = row
        while (first - 1 >= top && continues(first - 1) && row - first < 40) first--
        var last = row
        while (last < bottom && continues(last) && last - first < 40) last++
        val rows = (first..last).map { screen.getRowText(it) }
        return find(rows, row - first)
    }

    /** Web links go to the browser; a file:// link points at the Mac, so its path is copied instead. */
    private fun openLink(url: String): Boolean {
        val uri = Uri.parse(url)
        if (uri.scheme == "file") {
            val path = uri.path ?: return false
            if (LinkFinder.isImagePath(path)) {
                onOpenImage(path)
                return true
            }
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("caminho", path))
            Toast.makeText(context, L10n.str(R.string.main_mac_file_path_copied), Toast.LENGTH_SHORT).show()
            return true
        }
        return try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, L10n.str(R.string.main_no_app_link), Toast.LENGTH_SHORT).show()
            true
        }
    }

    override fun shouldBackButtonBeMappedToEscape() = false
    override fun shouldEnforceCharBasedInput() = true
    override fun shouldUseCtrlSpaceWorkaround() = false
    override fun isTerminalViewSelected() = true
    override fun copyModeChanged(copyMode: Boolean) {}
    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
    override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
    override fun onLongPress(event: MotionEvent) = false
    override fun readControlKey() = modifiers.readCtrl()
    override fun readAltKey() = modifiers.readAlt()
    override fun readShiftKey() = false
    override fun readFnKey() = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false
    override fun onEmulatorSet() { view?.setTerminalCursorBlinkerRate(0) }

    // --- logs ---
    override fun logError(tag: String?, message: String?) { Log.e(tag ?: "Term", message ?: "") }
    override fun logWarn(tag: String?, message: String?) { Log.w(tag ?: "Term", message ?: "") }
    override fun logInfo(tag: String?, message: String?) { Log.i(tag ?: "Term", message ?: "") }
    override fun logDebug(tag: String?, message: String?) {}
    override fun logVerbose(tag: String?, message: String?) {}
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) { Log.e(tag ?: "Term", message, e) }
    override fun logStackTrace(tag: String?, e: Exception?) { Log.e(tag ?: "Term", "error", e) }
}

/** How long the screen stays on after the terminal last changed. */
private const val AWAKE_MS = 5 * 60_000L
