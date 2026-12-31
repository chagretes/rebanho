package app.rebanho.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import app.rebanho.R

const val MIN_PANE_SHARE = 0.2f
const val MAX_PANE_SHARE = 0.8f

/**
 * Two panes with a bar between them: drag it to give one more room, tap it for swap, stack or
 * equal sizes, double-tap for equal sizes. [share] is the part of the space the pane shown first
 * takes. The panes stay where they are in the composition whatever the layout, so swapping or
 * stacking only moves them: the terminals keep their connection and their screen.
 */
@Composable
fun SplitPanes(
    stacked: Boolean,
    swapped: Boolean,
    share: Float,
    focusA: Boolean,
    onShare: (Float) -> Unit,
    onShareDone: () -> Unit,
    onSwap: () -> Unit,
    onToggleStacked: () -> Unit,
    a: @Composable (Modifier) -> Unit,
    b: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = share.coerceIn(MIN_PANE_SHARE, MAX_PANE_SHARE)
    val barPx = with(LocalDensity.current) { BAR.roundToPx() }
    // Measured size, read by the drag: kept out of state, written during layout.
    val total = remember { IntArray(1) }
    // A thin line over the pane the keyboard goes to.
    val mark: @Composable (Boolean) -> Unit = { on ->
        Box(Modifier.fillMaxWidth().height(2.dp).background(if (on) Palette.accent else Color.Transparent))
    }
    Layout(
        modifier = modifier,
        content = {
            Box { a(Modifier.fillMaxSize()); mark(focusA) }
            SplitBar(
                stacked = stacked,
                onDrag = { d -> if (total[0] > 0) onShare((s + d / total[0]).coerceIn(MIN_PANE_SHARE, MAX_PANE_SHARE)) },
                onDragStopped = onShareDone,
                onEqual = { onShare(0.5f); onShareDone() },
                onSwap = onSwap,
                onToggleStacked = onToggleStacked,
            )
            Box { b(Modifier.fillMaxSize()); mark(!focusA) }
        },
    ) { (pa, bar, pb), c ->
        val w = c.maxWidth
        val h = c.maxHeight
        val avail = ((if (stacked) h else w) - barPx).coerceAtLeast(0)
        total[0] = avail
        val firstSize = (avail * s).roundToInt()
        val secondSize = avail - firstSize
        fun fixed(size: Int) = if (stacked) Constraints.fixed(w, size) else Constraints.fixed(size, h)
        val (first, second) = if (swapped) pb to pa else pa to pb
        val p1 = first.measure(fixed(firstSize))
        val pBar = bar.measure(fixed(barPx))
        val p2 = second.measure(fixed(secondSize))
        layout(w, h) {
            if (stacked) {
                p1.place(0, 0); pBar.place(0, firstSize); p2.place(0, firstSize + barPx)
            } else {
                p1.place(0, 0); pBar.place(firstSize, 0); p2.place(firstSize + barPx, 0)
            }
        }
    }
}

private val BAR = 16.dp

@Composable
private fun SplitBar(
    stacked: Boolean,
    onDrag: (Float) -> Unit,
    onDragStopped: () -> Unit,
    onEqual: () -> Unit,
    onSwap: () -> Unit,
    onToggleStacked: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val drag by rememberUpdatedState(onDrag)
    val state = rememberDraggableState { drag(it) }
    val equal by rememberUpdatedState(onEqual)
    val desc = stringResource(R.string.split_handle)
    Box(
        Modifier
            .fillMaxSize()
            .background(Palette.bg)
            .semantics { contentDescription = desc }
            .draggable(state, if (stacked) Orientation.Vertical else Orientation.Horizontal, onDragStopped = { onDragStopped() })
            .pointerInput(Unit) { detectTapGestures(onTap = { menu = true }, onDoubleTap = { equal() }) },
        contentAlignment = Alignment.Center,
    ) {
        // The line between the panes, and a grip on it that says it moves.
        Box(if (stacked) Modifier.fillMaxWidth().height(1.dp).background(Palette.line) else Modifier.fillMaxHeight().width(1.dp).background(Palette.line))
        Box(
            (if (stacked) Modifier.width(44.dp).height(5.dp) else Modifier.width(5.dp).height(44.dp))
                .clip(RoundedCornerShape(50)).background(Palette.muted.copy(alpha = 0.7f)),
        )
        // Anchored to the grip, so the menu opens where the finger is rather than at a corner.
        Box(Modifier.align(Alignment.Center)) {
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.split_swap)) }, onClick = { menu = false; onSwap() })
            DropdownMenuItem(
                text = { Text(stringResource(if (stacked) R.string.split_side_by_side else R.string.split_stacked)) },
                onClick = { menu = false; onToggleStacked() },
            )
            DropdownMenuItem(text = { Text(stringResource(R.string.split_equal)) }, onClick = { menu = false; onEqual() })
        }
        }
    }
}
