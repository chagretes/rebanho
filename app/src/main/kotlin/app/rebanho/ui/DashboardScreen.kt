package app.rebanho.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.runtime.mutableFloatStateOf
import app.rebanho.term.Profile
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rebanho.R
import app.rebanho.data.AgentRow
import app.rebanho.data.AgentSection
import app.rebanho.data.Herd
import app.rebanho.data.LinkState
import app.rebanho.data.Machine
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.alpha
import app.rebanho.protocol.Terminal
import app.rebanho.protocol.needsAttention

/** Rows of the spaces tree, flattened so the gamepad can walk them. */
private sealed interface Row_ {
    val key: String
    /** A computer, when there is more than one: its name, how the link is, ＋ for a space. */
    data class MachineHeader(val m: Machine, val count: Int, val attention: Int) : Row_ {
        override val key = "m:${m.id}"
    }
    /** A computer that isn't connected: why, and "try again". */
    data class MachineState(val m: Machine) : Row_ {
        override val key = "ms:${m.id}"
    }
    data class Empty(val m: Machine) : Row_ {
        override val key = "me:${m.id}"
    }
    data class Header(val m: Machine, val title: String, val subtitle: String, val spaceId: String, val count: Int, val attention: Int) : Row_ {
        override val key = "h:${m.id}:$spaceId"
        val collapseKey = "${m.id}:$spaceId"
    }
    data class TabLabel(val name: String, val id: String) : Row_ {
        override val key = "tab:$id"
    }
    data class Item(val m: Machine, val t: Terminal, val section: String) : Row_ {
        override val key = "$section:${m.key(t)}"
    }
}

private val LinkState.canRetry get() = this is LinkState.Offline || this is LinkState.Failed || this is LinkState.Idle

/**
 * The sidebar: every computer's spaces on top (can be hidden) and, below them, the open agents
 * of all of them in herdr's priority order. A handle between the two sets how much height each
 * one gets. Terminals are named by [termKey] (computer and address).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DashboardScreen(
    herd: Herd,
    selected: String?,
    padCursor: String?,
    compact: Boolean,
    gamepadConnected: Boolean,
    showSpaces: Boolean,
    split: Float,
    onShowSpaces: (Boolean) -> Unit,
    onSplit: (Float) -> Unit,
    onOpen: (key: String) -> Unit,
    onInterrupt: (Machine, Terminal) -> Unit,
    onSettings: () -> Unit,
    onAppearance: () -> Unit = {},
    onShowPadHelp: () -> Unit,
    openMod: String? = null,
    onOpenMod: (Machine, app.rebanho.mods.ModInfo) -> Unit = { _, _ -> },
    onNewMod: (Machine) -> Unit = {},
    onEditServer: (String) -> Unit = {},
    onAddServer: () -> Unit = {},
    onRetry: (String?) -> Unit = {},
    onNewSpace: (Machine) -> Unit = {},
    onNewTab: (Machine, spaceId: String) -> Unit = { _, _ -> },
    /** Long press on an agent: restart it (true: after writing a handoff). */
    onRestart: (Machine, Terminal, Boolean) -> Unit = { _, _, _ -> },
    /** Long press: open it beside the one on screen (a wide screen). */
    onOpenBeside: ((key: String) -> Unit)? = null,
) {
    val multi = herd.machines.size > 1
    val collapsed = remember { mutableStateMapOf<String, Boolean>() }
    val rows = remember(herd, collapsed.toMap()) {
        buildList<Row_> {
            herd.machines.forEach { m ->
                val connected = m.link is LinkState.Connected
                if (multi) add(Row_.MachineHeader(m, m.fleet.terminals.size, m.fleet.attention.size))
                if (multi && collapsed["m:${m.id}"] == true) return@forEach
                // Several computers: the header already says how the link is.
                if (!connected && !multi) add(Row_.MachineState(m))
                else if (connected && multi && m.fleet.terminals.isEmpty()) add(Row_.Empty(m))
                m.fleet.spaces.forEach { space ->
                    val header = Row_.Header(m, space.name, space.folder.replace(Regex("^/(Users|home)/[^/]+"), "~"), space.id, space.terminals.size, space.attention)
                    add(header)
                    if (collapsed[header.collapseKey] != true) {
                        space.tabs.forEach { tab ->
                            // Numbered tabs with one terminal each are noise; named or split tabs get a label.
                            val named = tab.name.toIntOrNull() == null
                            if (tab.id != app.rebanho.protocol.FleetLayout.OTHER_ID && ((named && space.tabs.size > 1) || tab.terminals.size > 1)) add(Row_.TabLabel(tab.name, m.id + space.id + tab.id))
                            tab.terminals.forEach { add(Row_.Item(m, it, m.id + space.id)) }
                        }
                    }
                }
            }
        }
    }
    val agents = remember(herd) { herd.agents }
    // The agents list as the Herdr app shows it: a header before each section, helpers under their agent.
    val agentItems = remember(herd) {
        val rows = herd.agentRows
        val counts = rows.filter { it.depth == 0 }.groupingBy { it.section }.eachCount()
        buildList<Any> {
            var last: AgentSection? = null
            for (r in rows) {
                if (r.depth == 0 && r.section != last) { last = r.section; add(r.section to (counts[r.section] ?: 0)) }
                add(r)
            }
        }
    }
    val spacesState = rememberLazyListState()
    val agentsState = rememberLazyListState()
    LaunchedEffect(padCursor, showSpaces) {
        if (showSpaces) {
            val i = rows.indexOfFirst { it is Row_.Item && it.m.key(it.t) == padCursor }
            if (i >= 0) spacesState.animateScrollToItem(maxOf(0, i - 2))
        } else {
            val i = agentItems.indexOfFirst { it is AgentRow && it.machine.key(it.terminal) == padCursor }
            if (i >= 0) agentsState.animateScrollToItem(maxOf(0, i - 2))
        }
    }
    val connected = herd.connected
    // ＋ on the section: the one computer that can take it; with several, each computer has its own.
    val newSpaceHere = if (!multi) connected.firstOrNull() else null

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = if (compact) 2.dp else 8.dp, bottom = if (compact) 0.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (compact) {
                // A short screen (Note 8 lying down, DeX): title and link share one line, no pills.
                Text("Rebanho", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(1f)) { ServerLine(herd, onEditServer, onAddServer) }
            } else {
                Column(Modifier.weight(1f)) {
                    Text("Rebanho", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    ServerLine(herd, onEditServer, onAddServer)
                }
            }
            if (gamepadConnected) IconButton(onClick = onShowPadHelp) { Icon(Icons.Default.SportsEsports, stringResource(R.string.main_cd_controller), tint = Palette.accent) }
            IconButton(onClick = onAppearance) { Icon(Icons.Default.Palette, stringResource(R.string.main_cd_appearance), tint = Palette.muted) }
            IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, stringResource(R.string.main_cd_settings), tint = Palette.muted) }
        }
        if (!compact) Summary(herd)
        val withMods = herd.machines.filter { it.mods.isNotEmpty() }
        val canAdd = connected.filter { it.modsHome != null }
        if (withMods.isNotEmpty() || canAdd.isNotEmpty()) ModsBar(herd, withMods.size > 1, canAdd, openMod, compact, onOpenMod, onNewMod)

        if (!multi && herd.terminals.isEmpty() && newSpaceHere != null) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.main_no_terminals), color = Palette.muted)
                Spacer(Modifier.height(12.dp))
                androidx.compose.material3.OutlinedButton(onClick = { onNewSpace(newSpaceHere) }) { Text("＋ " + stringResource(R.string.main_new_space)) }
            }
            return@Column
        }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
            var share by remember { mutableFloatStateOf(split.coerceIn(MIN_SPLIT, MAX_SPLIT)) }
            Column(Modifier.fillMaxSize()) {
                SectionHeader(
                    title = stringResource(R.string.main_section_spaces),
                    count = herd.machines.sumOf { it.fleet.spaces.size },
                    expanded = showSpaces,
                    onToggle = { onShowSpaces(!showSpaces) },
                    onAdd = newSpaceHere?.let { m -> { onNewSpace(m) } },
                    addLabel = stringResource(R.string.main_new_space),
                )
                if (showSpaces) {
                    LazyColumn(state = spacesState, modifier = Modifier.weight(share).fillMaxWidth()) {
                        items(rows, key = { it.key }) { row ->
                            when (row) {
                                is Row_.MachineHeader -> MachineHeader(
                                    row, collapsed["m:${row.m.id}"] == true,
                                    onToggle = { collapsed["m:${row.m.id}"] = !(collapsed["m:${row.m.id}"] ?: false) },
                                    onRetry = { onRetry(row.m.id) },
                                    onAdd = if (row.m.link is LinkState.Connected) ({ onNewSpace(row.m) }) else null,
                                )
                                is Row_.MachineState -> MachineState(row.m, indent = multi, onRetry = { onRetry(row.m.id) })
                                is Row_.Empty -> Text(
                                    stringResource(R.string.main_machine_no_terminals), color = Palette.muted, fontSize = 13.sp,
                                    modifier = Modifier.padding(start = 28.dp, top = 4.dp, bottom = 6.dp),
                                )
                                is Row_.Header -> SpaceHeader(
                                    row, collapsed[row.collapseKey] == true,
                                    onAddTab = if (row.m.link is LinkState.Connected && row.spaceId != app.rebanho.protocol.FleetLayout.OTHER_ID) ({ onNewTab(row.m, row.spaceId) }) else null,
                                ) {
                                    collapsed[row.collapseKey] = !(collapsed[row.collapseKey] ?: false)
                                }
                                is Row_.TabLabel -> Text(
                                    row.name,
                                    color = Palette.muted,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(start = 28.dp, top = 6.dp, bottom = 2.dp),
                                )
                                is Row_.Item -> TerminalRow(
                                    t = row.t,
                                    selected = row.m.key(row.t) == selected,
                                    padCursor = showSpaces && row.m.key(row.t) == padCursor,
                                    onOpen = { onOpen(row.m.key(row.t)) },
                                    onInterrupt = { onInterrupt(row.m, row.t) },
                                    offline = row.m.link !is LinkState.Connected,
                                    onRestart = { h -> onRestart(row.m, row.t, h) },
                                    onOpenBeside = onOpenBeside?.let { f -> { f(row.m.key(row.t)) } },
                                )
                            }
                        }
                    }
                    SplitHandle(
                        onDrag = { dy -> share = (share + dy / heightPx).coerceIn(MIN_SPLIT, MAX_SPLIT) },
                        onDragStopped = { onSplit(share) },
                    )
                }
                SectionHeader(title = stringResource(R.string.main_section_agents), count = agents.size, expanded = null, onToggle = null)
                Box(Modifier.weight(if (showSpaces) 1f - share else 1f).fillMaxWidth()) {
                    if (agents.isEmpty()) {
                        Text(
                            stringResource(R.string.main_no_agents),
                            color = Palette.muted, fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    } else {
                        LazyColumn(state = agentsState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                            items(agentItems, key = { if (it is AgentRow) "ag:" + it.rowKey else "sec:" + (it as Pair<*, *>).first }) { item ->
                                if (item is AgentRow) {
                                    val m = item.machine
                                    val t = item.terminal
                                    Box(Modifier.padding(start = (item.depth * 18).dp)) {
                                        TerminalRow(
                                            t = t,
                                            selected = m.key(t) == selected,
                                            padCursor = !showSpaces && m.key(t) == padCursor,
                                            onOpen = { onOpen(m.key(t)) },
                                            onInterrupt = { onInterrupt(m, t) },
                                            detail = agentDetail(m, t, multi),
                                            dense = true,
                                            offline = m.link !is LinkState.Connected,
                                            onRestart = { h -> onRestart(m, t, h) },
                                            onOpenBeside = onOpenBeside?.let { f -> { f(m.key(t)) } },
                                        )
                                    }
                                } else {
                                    val (section, count) = item as Pair<*, *>
                                    AgentSectionHeader(section as AgentSection, count as Int)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A section of the agents list, in the color of its state, with how many agents it has. */
@Composable
private fun AgentSectionHeader(section: AgentSection, count: Int) {
    val (label, word) = when (section) {
        AgentSection.PINNED -> R.string.main_agents_pinned to null
        AgentSection.NEEDS_YOU -> R.string.main_agents_needs_you to "blocked"
        AgentSection.DONE -> R.string.main_agents_done to "done"
        AgentSection.WORKING -> R.string.main_agents_working to "working"
        AgentSection.IDLE -> R.string.main_agents_idle to null
    }
    Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 10.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), color = if (word == null) Palette.muted else statusColor(word), fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.width(6.dp))
        Text("$count", color = Palette.muted, fontSize = 12.sp)
    }
}

private const val MIN_SPLIT = 0.15f
private const val MAX_SPLIT = 0.85f

/** What the agent is doing, else what it is; where it sits (and on which computer, when there are several). */
private fun agentDetail(m: Machine, t: Terminal, multi: Boolean): String {
    val what = t.status?.msg?.takeIf { it.isNotBlank() } ?: Profile.of(t).title
    val where = m.fleet.whereOf(t.address)
    return listOfNotNull(if (multi) m.label else null, where, what).joinToString(" · ")
}

/** A computer in the tree: name, link or terminal count, and what can be done with it. */
@Composable
private fun MachineHeader(h: Row_.MachineHeader, collapsed: Boolean, onToggle: () -> Unit, onRetry: () -> Unit, onAdd: (() -> Unit)?) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 2.dp)
            .clip(rounded(10))
            .background(Palette.surface2)
            .clickable(onClick = onToggle)
            .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Computer, null, tint = if (h.m.link is LinkState.Connected) Palette.accent else Palette.muted, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(h.m.label, fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (h.m.link is LinkState.Connected) {
                Text(pluralStringResource(R.plurals.main_terminals_count, h.count, h.count), color = Palette.muted, fontSize = 12.sp)
            } else LinkLine(h.m.link, h.m.label, small = true)
        }
        if (h.attention > 0) {
            Text("${h.attention}", color = if (Palette.blocked.isLight()) Color(0xFF0E1116) else Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Palette.blocked).padding(horizontal = 7.dp, vertical = 1.dp))
            Spacer(Modifier.width(6.dp))
        }
        if (h.m.link.canRetry) TextButton(onClick = onRetry) { Text(stringResource(R.string.main_try_again), color = Palette.accent, fontSize = 13.sp) }
        if (onAdd != null) {
            Icon(Icons.Default.Add, stringResource(R.string.main_new_space_on, h.m.label), tint = Palette.accent, modifier = Modifier.size(22.dp).clip(RoundedCornerShape(50)).clickable(onClick = onAdd))
            Spacer(Modifier.width(8.dp))
        }
        Icon(if (collapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess, null, tint = Palette.muted)
    }
}

/** Why a computer isn't connected, with "try again" when it gave up or failed. */
@Composable
private fun MachineState(m: Machine, indent: Boolean, onRetry: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = if (indent) 28.dp else 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { LinkLine(m.link, m.label, small = true) }
        if (m.link.canRetry) TextButton(onClick = onRetry) { Text(stringResource(R.string.main_try_again), color = Palette.accent) }
    }
}

@Composable
private fun SectionHeader(title: String, count: Int, expanded: Boolean?, onToggle: (() -> Unit)?, onAdd: (() -> Unit)? = null, addLabel: String = "") {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Palette.surface.copy(alpha = 0.6f))
            .then(if (onToggle != null) Modifier.clickable(onClick = onToggle) else Modifier)
            .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title.uppercase(), color = Palette.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
        if (onAdd != null) {
            Icon(Icons.Default.Add, addLabel, tint = Palette.accent, modifier = Modifier.size(20.dp).clip(RoundedCornerShape(50)).clickable(onClick = onAdd))
            Spacer(Modifier.width(14.dp))
        }
        Text("$count", color = Palette.muted, fontSize = 12.sp)
        if (expanded != null) {
            Spacer(Modifier.width(4.dp))
            Icon(
                if (expanded) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                stringResource(if (expanded) R.string.main_hide_spaces else R.string.main_show_spaces),
                tint = Palette.muted,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** A bar to drag up or down; it gives height to one section and takes it from the other. */
@Composable
private fun SplitHandle(onDrag: (Float) -> Unit, onDragStopped: () -> Unit) {
    val state = rememberDraggableState(onDrag)
    Box(
        Modifier
            .fillMaxWidth()
            .height(22.dp)
            .draggable(state, Orientation.Vertical, onDragStopped = { onDragStopped() }),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(44.dp).height(4.dp).clip(RoundedCornerShape(50)).background(Palette.muted.copy(alpha = 0.6f)))
    }
}

@Composable
private fun Summary(herd: Herd) {
    val terminals = herd.terminals
    val working = terminals.count { it.statusWord == "working" }
    val waiting = herd.attention
    val done = terminals.count { it.statusWord == "done" }
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Pill(pluralStringResource(R.plurals.main_terminals_count, terminals.size, terminals.size), Palette.muted)
        if (working > 0) Pill(pluralStringResource(R.plurals.main_working_count, working, working), Palette.working)
        if (waiting > 0) Pill(pluralStringResource(R.plurals.main_waiting_count, waiting, waiting), Palette.blocked)
        if (done > 0) Pill(pluralStringResource(R.plurals.main_done_count, done, done), Palette.done)
    }
}

/**
 * The mobile mods of every computer, one chip each: a tap opens it where the terminal goes.
 * [named]: mods come from more than one computer, so each chip says which. ＋ makes one on a
 * computer that can take it (a menu picks the computer when there are several).
 */
@Composable
private fun ModsBar(
    herd: Herd,
    named: Boolean,
    canAdd: List<Machine>,
    open: String?,
    compact: Boolean,
    onOpen: (Machine, app.rebanho.mods.ModInfo) -> Unit,
    onNew: (Machine) -> Unit,
) {
    val all = herd.machines.flatMap { m -> m.mods.map { m to it } }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = if (compact) 2.dp else 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        all.forEach { (machine, m) ->
            val on = machine.key(m.name) == open
            Row(
                Modifier.clip(rounded(10))
                    .background(if (on) Palette.accent.copy(alpha = 0.2f) else Palette.surface2)
                    .clickable { onOpen(machine, m) }
                    .padding(horizontal = 12.dp, vertical = if (compact) 5.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(m.icon, fontSize = 15.sp)
                Spacer(Modifier.width(6.dp))
                Text(m.title, color = if (on) Palette.accent else if (machine.link is LinkState.Connected) Palette.text else Palette.muted, fontSize = 14.sp, maxLines = 1, softWrap = false)
                if (named) {
                    Spacer(Modifier.width(6.dp))
                    Text(machine.label, color = Palette.muted, fontSize = 11.sp, maxLines = 1, softWrap = false)
                }
            }
        }
        if (canAdd.isNotEmpty()) Box {
            var pick by remember { mutableStateOf(false) }
            Text(
                if (all.isEmpty()) stringResource(R.string.main_new_mod) else "＋", color = Palette.muted, fontSize = 14.sp, maxLines = 1, softWrap = false,
                modifier = Modifier.clip(rounded(10)).border(1.dp, Palette.line, rounded(10))
                    .clickable { if (canAdd.size == 1) onNew(canAdd.first()) else pick = true }
                    .padding(horizontal = 14.dp, vertical = if (compact) 5.dp else 8.dp),
            )
            DropdownMenu(pick, { pick = false }) {
                canAdd.forEach { m ->
                    DropdownMenuItem(text = { Text(stringResource(R.string.main_new_mod_on, m.label)) }, onClick = { pick = false; onNew(m) })
                }
            }
        }
    }
}

@Composable
private fun Pill(text: String, color: Color) {
    Text(
        text, color = color, fontSize = 12.sp, maxLines = 1, softWrap = false,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.12f)).padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpaceHeader(h: Row_.Header, collapsed: Boolean, onAddTab: (() -> Unit)?, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onToggle)
            .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(h.title, fontWeight = FontWeight.SemiBold, color = Palette.text)
            if (h.subtitle.isNotBlank()) Text(h.subtitle, color = Palette.muted, fontSize = 11.sp, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (h.attention > 0 && h.spaceId != "_attention") {
            Text("${h.attention}", color = if (Palette.blocked.isLight()) Color(0xFF0E1116) else Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Palette.blocked).padding(horizontal = 7.dp, vertical = 1.dp))
            Spacer(Modifier.width(6.dp))
        }
        if (onAddTab != null) {
            Icon(Icons.Default.Add, stringResource(R.string.main_new_tab), tint = Palette.muted, modifier = Modifier.size(20.dp).clip(RoundedCornerShape(50)).clickable(onClick = onAddTab))
            Spacer(Modifier.width(12.dp))
        }
        Text("${h.count}", color = Palette.muted, fontSize = 12.sp)
        if (h.spaceId != "_attention") Icon(if (collapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess, null, tint = Palette.muted)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TerminalRow(
    t: Terminal, selected: Boolean, padCursor: Boolean, onOpen: () -> Unit, onInterrupt: () -> Unit,
    detail: String? = null, dense: Boolean = false,
    /** Its computer isn't connected: what it last said, dimmed. */
    offline: Boolean = false,
    onRestart: (handoff: Boolean) -> Unit = {},
    onOpenBeside: (() -> Unit)? = null,
) {
    var menu by remember { mutableStateOf(false) }
    val bg = when {
        selected -> Palette.surface3
        t.needsAttention -> Palette.blocked.copy(alpha = 0.08f)
        else -> Palette.surface
    }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = if (dense) 2.dp else 3.dp)
                .clip(rounded(10))
                .background(bg)
                .then(if (padCursor) Modifier.border(2.dp, Palette.accent, rounded(10)) else Modifier)
                .combinedClickable(onClick = onOpen, onLongClick = { menu = true })
                .then(if (offline) Modifier.alpha(0.5f) else Modifier)
                .padding(horizontal = 12.dp, vertical = if (dense) 6.dp else 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(t.statusWord)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(t.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                val line = detail ?: t.status?.msg?.takeIf { it.isNotBlank() }
                    ?: (t.foreground?.cwd ?: t.cwd).replace(Regex("^/(Users|home)/[^/]+"), "~")
                Text(line, color = Palette.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            if (dense) {
                // One compact column: the state word in its colour and how long ago.
                Column(horizontalAlignment = Alignment.End) {
                    Text(statusLabel(t), color = statusColor(t.statusWord), fontSize = 12.sp, maxLines = 1)
                    val when_ = ago(t.statusMs)
                    if (when_.isNotEmpty()) Text(when_, color = Palette.muted, fontSize = 11.sp)
                }
            } else Column(horizontalAlignment = Alignment.End) {
                StatusChip(t)
                val when_ = ago(t.statusMs)
                if (when_.isNotEmpty()) Text(when_, color = Palette.muted, fontSize = 11.sp)
            }
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.main_open)) }, onClick = { menu = false; onOpen() })
            if (onOpenBeside != null) DropdownMenuItem(text = { Text(stringResource(R.string.more_open_beside)) }, onClick = { menu = false; onOpenBeside() })
            DropdownMenuItem(text = { Text(stringResource(R.string.main_interrupt)) }, onClick = { menu = false; onInterrupt() })
            if (!offline && app.rebanho.data.AgentRestart.resumeLine(t, false) != null) {
                DropdownMenuItem(text = { Text(stringResource(R.string.more_restart)) }, onClick = { menu = false; onRestart(false) })
                DropdownMenuItem(text = { Text(stringResource(R.string.more_restart_handoff)) }, onClick = { menu = false; onRestart(true) })
            }
        }
    }
}

/**
 * The link line under the title. One computer: how its link is. Several: how many are connected.
 * A tap lists them, each with its state, to open its settings, and one more to add.
 */
@Composable
private fun ServerLine(herd: Herd, onEdit: (String) -> Unit, onAdd: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.clip(rounded(6)).clickable { open = true }.padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f, fill = false)) {
                val one = herd.machines.singleOrNull()
                if (one != null) LinkLine(one.link, one.server.name)
                else {
                    val n = herd.connected.size
                    val all = herd.machines.size
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(if (herd.machines.any { it.link is LinkState.Connecting }) "working" else null, 8.dp)
                        Spacer(Modifier.padding(4.dp))
                        Text(
                            stringResource(R.string.main_computers_connected, n, all), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = when (n) { all -> Palette.accent; 0 -> Palette.error; else -> Palette.blocked },
                        )
                    }
                }
            }
            Icon(Icons.Default.ArrowDropDown, stringResource(R.string.main_servers), tint = Palette.muted, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(open, { open = false }) {
            herd.machines.forEach { m ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(m.label, fontWeight = FontWeight.Medium)
                            LinkLine(m.link, m.label, small = true)
                        }
                    },
                    leadingIcon = { Icon(Icons.Default.Computer, null, tint = if (m.link is LinkState.Connected) Palette.accent else Palette.muted) },
                    onClick = { open = false; onEdit(m.id) },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.main_add_server)) },
                leadingIcon = { Icon(Icons.Default.Add, null, tint = Palette.muted) },
                onClick = { open = false; onAdd() },
            )
        }
    }
}
