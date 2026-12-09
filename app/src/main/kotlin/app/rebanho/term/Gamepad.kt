package app.rebanho.term

import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.annotation.StringRes
import app.rebanho.L10n
import app.rebanho.R
import com.termux.terminal.KeyHandler
import kotlin.math.abs

/** What a controller button does. The screen decides what each means where it is. */
enum class PadAction(private val fixedLabel: String?, @StringRes private val labelRes: Int = 0) {
    ENTER("Enter"),
    ESC("Esc"),
    TAB("Tab"),
    SHIFT_TAB("⇧Tab"),
    UP("↑"), DOWN("↓"), LEFT("←"), RIGHT("→"),
    PREV_TERMINAL(null, R.string.core_pad_prev_terminal),
    NEXT_TERMINAL(null, R.string.core_pad_next_terminal),
    PAGE_UP(null, R.string.core_pad_scroll_up),
    PAGE_DOWN(null, R.string.core_pad_scroll_down),
    CTRL_C("Ctrl+C"),
    BOTTOM(null, R.string.core_pad_bottom),
    PALETTE(null, R.string.core_pad_palette),
    DASHBOARD(null, R.string.core_pad_dashboard);

    /** Literal key names stay as they are; words are resolved when read, in the current language. */
    val label: String get() = fixedLabel ?: L10n.str(labelRes)
}

/**
 * Default layout (Xbox naming; Nintendo-style pads report the same key codes by position):
 *  A Enter · B Esc · X Tab · Y ⇧Tab · D-pad / left stick arrows · L1/R1 previous/next terminal ·
 *  L2/R2 scroll · L3 Ctrl+C · R3 back to bottom · Start shortcut palette · Select/Back dashboard.
 */
object GamepadMap {
    val buttons: Map<Int, PadAction> = mapOf(
        KeyEvent.KEYCODE_BUTTON_A to PadAction.ENTER,
        KeyEvent.KEYCODE_BUTTON_B to PadAction.ESC,
        KeyEvent.KEYCODE_BUTTON_X to PadAction.TAB,
        KeyEvent.KEYCODE_BUTTON_Y to PadAction.SHIFT_TAB,
        KeyEvent.KEYCODE_DPAD_UP to PadAction.UP,
        KeyEvent.KEYCODE_DPAD_DOWN to PadAction.DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT to PadAction.LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT to PadAction.RIGHT,
        KeyEvent.KEYCODE_BUTTON_L1 to PadAction.PREV_TERMINAL,
        KeyEvent.KEYCODE_BUTTON_R1 to PadAction.NEXT_TERMINAL,
        KeyEvent.KEYCODE_BUTTON_L2 to PadAction.PAGE_UP,
        KeyEvent.KEYCODE_BUTTON_R2 to PadAction.PAGE_DOWN,
        KeyEvent.KEYCODE_BUTTON_THUMBL to PadAction.CTRL_C,
        KeyEvent.KEYCODE_BUTTON_THUMBR to PadAction.BOTTOM,
        KeyEvent.KEYCODE_BUTTON_START to PadAction.PALETTE,
        KeyEvent.KEYCODE_BUTTON_SELECT to PadAction.DASHBOARD,
        KeyEvent.KEYCODE_BUTTON_MODE to PadAction.DASHBOARD,
    )

    fun isGamepad(event: KeyEvent): Boolean {
        val src = event.source
        val fromPad = (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        // Keyboards also send DPAD_* for their arrow keys: only gamepad-sourced arrows count.
        return fromPad || KeyEvent.isGamepadButton(event.keyCode)
    }

    fun isJoystick(event: MotionEvent): Boolean =
        (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK &&
            event.action == MotionEvent.ACTION_MOVE

    /** Sends the plain terminal actions; returns false for the ones the screen handles. */
    fun sendToTerminal(action: PadAction, sink: KeySink): Boolean {
        when (action) {
            PadAction.ENTER -> sink.key(KeyEvent.KEYCODE_ENTER)
            PadAction.ESC -> sink.key(KeyEvent.KEYCODE_ESCAPE)
            PadAction.TAB -> sink.key(KeyEvent.KEYCODE_TAB)
            PadAction.SHIFT_TAB -> sink.key(KeyEvent.KEYCODE_TAB, KeyHandler.KEYMOD_SHIFT)
            PadAction.UP -> sink.key(KeyEvent.KEYCODE_DPAD_UP)
            PadAction.DOWN -> sink.key(KeyEvent.KEYCODE_DPAD_DOWN)
            PadAction.LEFT -> sink.key(KeyEvent.KEYCODE_DPAD_LEFT)
            PadAction.RIGHT -> sink.key(KeyEvent.KEYCODE_DPAD_RIGHT)
            PadAction.PAGE_UP -> sink.scroll(-10)
            PadAction.PAGE_DOWN -> sink.scroll(10)
            PadAction.CTRL_C -> sink.ctrl('c')
            else -> return false
        }
        return true
    }
}

/**
 * Turns analog sticks into repeated arrows (left) and smooth scrolling (right), and hat axes
 * (pads that report the D-pad as an axis) into arrows.
 */
class StickReader(private val onAction: (PadAction) -> Unit, private val onScroll: (Int) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var heldArrow: PadAction? = null
    private var scrollSpeed = 0f
    private var hatX = 0f
    private var hatY = 0f

    private val repeatArrow = object : Runnable {
        override fun run() {
            val a = heldArrow ?: return
            onAction(a)
            handler.postDelayed(this, 90)
        }
    }

    private val repeatScroll = object : Runnable {
        override fun run() {
            if (abs(scrollSpeed) < 0.25f) return
            onScroll(if (scrollSpeed > 0) 1 else -1)
            handler.postDelayed(this, (140 / abs(scrollSpeed)).toLong().coerceIn(20, 200))
        }
    }

    fun onMotion(event: MotionEvent): Boolean {
        // Hat (D-pad as axes).
        val hx = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hy = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        if (hx != hatX || hy != hatY) {
            if (hx < -0.5f && hatX >= -0.5f) onAction(PadAction.LEFT)
            if (hx > 0.5f && hatX <= 0.5f) onAction(PadAction.RIGHT)
            if (hy < -0.5f && hatY >= -0.5f) onAction(PadAction.UP)
            if (hy > 0.5f && hatY <= 0.5f) onAction(PadAction.DOWN)
            hatX = hx; hatY = hy
        }

        // Left stick: arrows that repeat while held.
        val x = event.getAxisValue(MotionEvent.AXIS_X)
        val y = event.getAxisValue(MotionEvent.AXIS_Y)
        val arrow = when {
            abs(x) < 0.55f && abs(y) < 0.55f -> null
            abs(x) > abs(y) -> if (x > 0) PadAction.RIGHT else PadAction.LEFT
            else -> if (y > 0) PadAction.DOWN else PadAction.UP
        }
        if (arrow != heldArrow) {
            handler.removeCallbacks(repeatArrow)
            heldArrow = arrow
            if (arrow != null) {
                onAction(arrow)
                handler.postDelayed(repeatArrow, 350)
            }
        }

        // Right stick: scroll, faster the further it is pushed.
        val ry = event.getAxisValue(MotionEvent.AXIS_RZ).let { if (abs(it) > 0.2f) it else event.getAxisValue(MotionEvent.AXIS_RY) }
        val speed = if (abs(ry) < 0.25f) 0f else ry
        val wasIdle = abs(scrollSpeed) < 0.25f
        scrollSpeed = speed
        if (wasIdle && abs(speed) >= 0.25f) handler.post(repeatScroll)
        return true
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        heldArrow = null
        scrollSpeed = 0f
    }
}
