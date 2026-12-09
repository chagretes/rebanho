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
import androidx.compose.material.icons.filled.Check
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
import app.rebanho.data.FleetUi
import app.rebanho.data.LinkState
import app.rebanho.protocol.Terminal
import app.rebanho.protocol.needsAttention

/** Rows of the spaces tree, flattened so the gamepad can walk them. */
private sealed interface Row_ {
    val key: String
    data class Header(val title: String, val subtitle: String, val spaceId: String, val count: Int, val attention: Int) : Row_ {
        override val key = "h:$spaceId"
    }
    data class TabLabel(val name: String, val id: String) : Row_ {
        override val key = "tab:$id"
    }
    data class Item(val t: Terminal, val section: String) : Row_ {
        override val key = "$section:${t.address}"
    }
}

/**
 * The sidebar: the spaces tree on top (can be hidden) and, below it, the open agents in herdr's
 * priority order. A handle between the two sets how much height each one gets.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DashboardScreen(
    fleet: FleetUi,
    link: LinkState,
    selected: String?,
    padCursor: String?,
    compact: Boolean,
    gamepadConnected: Boolean,
    showSpaces: Boolean,
    split: Float,
    onShowSpaces: (Boolean) -> Unit,
    onSplit: (Float) -> Unit,
    onOpen: (Terminal) -> Unit,
    onInterrupt: (Terminal) -> Unit,
    onSettings: () -> Unit,
    onAppearance: () -> Unit = {},
    onShowPadHelp: () -> Unit,
    mods: List<app.rebanho.mods.ModInfo> = emptyList(),
    openMod: String? = null,
    onOpenMod: (app.rebanho.mods.ModInfo) -> Unit = {},
    /** Shows the mods bar even without mods, with ＋ to make one. */
    canAddMods: Boolean = false,
    onNewMod: () -> Unit = {},
    servers: List<app.rebanho.data.HostConfig> = emptyList(),
    activeServer: String? = null,
    onSwitchServer: (String) -> Unit = {},
    onAddServer: () -> Unit = {},
    /** Null while there's no connection: no ＋ for spaces and tabs. */
    onNewSpace: (() -> Unit)? = null,
    onNewTab: ((spaceId: String) -> Unit)? = null,
) {
    val collapsed = remember { mutableStateMapOf<String, Boolean>() }
    val rows = remember(fleet, collapsed.toMap()) {
        buildList<Row_> {
            fleet.spaces.forEach { space ->
                add(Row_.Header(space.name, space.folder.replace(Regex("^/Users/[^/]+"), "~"), space.id, space.terminals.size, space.attention))
                if (collapsed[space.id] != true) {
                    space.tabs.forEach { tab ->
                        // Numbered tabs with one terminal each are noise; named or split tabs get a label.
                        val named = tab.name.toIntOrNull() == null
                        if (tab.id != app.rebanho.protocol.FleetLayout.OTHER_ID && ((named && space.tabs.size > 1) || tab.terminals.size > 1)) add(Row_.TabLabel(tab.name, space.id + tab.id))
                        tab.terminals.forEach { add(Row_.Item(it, space.id)) }
                    }
                }
            }
        }
    }
    val agents = remember(fleet) { fleet.agents }
    val spacesState = rememberLazyListState()
    val agentsState = rememberLazyListState()
    LaunchedEffect(padCursor, showSpaces) {
        if (showSpaces) {
            val i = rows.indexOfFirst { it is Row_.Item && it.t.address == padCursor }
            if (i >= 0) spacesState.animateScrollToItem(maxOf(0, i - 2))
        } else {
            val i = agents.indexOfFirst { it.address == padCursor }
            if (i >= 0) agentsState.animateScrollToItem(maxOf(0, i - 2))
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = if (compact) 2.dp else 8.dp, bottom = if (compact) 0.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (compact) {
                // A short screen (Note 8 lying down, DeX): title and link share one line, no pills.
                Text("Rebanho", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(1f)) { ServerLine(link, servers, activeServer, onSwitchServer, onAddServer) }
            } else {
                Column(Modifier.weight(1f)) {
                    Text("Rebanho", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    ServerLine(link, servers, activeServer, onSwitchServer, onAddServer)
                }
            }
            if (gamepadConnected) IconButton(onClick = onShowPadHelp) { Icon(Icons.Default.SportsEsports, stringResource(R.string.main_cd_controller), tint = Palette.accent) }
            IconButton(onClick = onAppearance) { Icon(Icons.Default.Palette, stringResource(R.string.main_cd_appearance), tint = Palette.muted) }
            IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, stringResource(R.string.main_cd_settings), tint = Palette.muted) }
        }
        if (!compact) Summary(fleet)
        if (mods.isNotEmpty() || canAddMods) ModsBar(mods, openMod, compact, onOpenMod, onNewMod)

        if (fleet.terminals.isEmpty() && link is LinkState.Connected) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.main_no_terminals), color = Palette.muted)
                if (onNewSpace != null) {
                    Spacer(Modifier.height(12.dp))
                    androidx.compose.material3.OutlinedButton(onClick = onNewSpace) { Text("＋ " + stringResource(R.string.main_new_space)) }
                }
            }
            return@Column
        }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
            var share by remember { mutableFloatStateOf(split.coerceIn(MIN_SPLIT, MAX_SPLIT)) }
            Column(Modifier.fillMaxSize()) {
                SectionHeader(
                    title = stringResource(R.string.main_section_spaces),
                    count = fleet.spaces.size,
                    expanded = showSpaces,
                    onToggle = { onShowSpaces(!showSpaces) },
                    onAdd = onNewSpace,
                    addLabel = stringResource(R.string.main_new_space),
                )
                if (showSpaces) {
                    LazyColumn(state = spacesState, modifier = Modifier.weight(share).fillMaxWidth()) {
                        items(rows, key = { it.key }) { row ->
                            when (row) {
                                is Row_.Header -> SpaceHeader(
                                    row, collapsed[row.spaceId] == true,
                                    onAddTab = if (onNewTab != null && row.spaceId != app.rebanho.protocol.FleetLayout.OTHER_ID) ({ onNewTab(row.spaceId) }) else null,
                                ) {
                                    collapsed[row.spaceId] = !(collapsed[row.spaceId] ?: false)
                                }
                                is Row_.TabLabel -> Text(
                                    row.name,
                                    color = Palette.muted,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(start = 28.dp, top = 6.dp, bottom = 2.dp),
                                )
                                is Row_.Item -> TerminalRow(
                                    t = row.t,
                                    selected = row.t.address == selected,
                                    padCursor = showSpaces && row.t.address == padCursor,
                                    onOpen = { onOpen(row.t) },
                                    onInterrupt = { onInterrupt(row.t) },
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
                            items(agents, key = { "ag:" + it.address }) { t ->
                                TerminalRow(
                                    t = t,
                                    selected = t.address == selected,
                                    padCursor = !showSpaces && t.address == padCursor,
                                    onOpen = { onOpen(t) },
                                    onInterrupt = { onInterrupt(t) },
                                    detail = agentDetail(t, fleet),
                                    dense = true,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val MIN_SPLIT = 0.15f
private const val MAX_SPLIT = 0.85f

/** What the agent is doing, else what it is and where it sits. */
private fun agentDetail(t: Terminal, fleet: FleetUi): String {
    val what = t.status?.msg?.takeIf { it.isNotBlank() } ?: Profile.of(t).title
    return listOfNotNull(fleet.whereOf(t.address), what).joinToString(" · ")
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
private fun Summary(fleet: FleetUi) {
    val working = fleet.terminals.count { it.statusWord == "working" }
    val waiting = fleet.attention.size
    val done = fleet.terminals.count { it.statusWord == "done" }
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Pill(pluralStringResource(R.plurals.main_terminals_count, fleet.terminals.size, fleet.terminals.size), Palette.muted)
        if (working > 0) Pill(pluralStringResource(R.plurals.main_working_count, working, working), Palette.working)
        if (waiting > 0) Pill(pluralStringResource(R.plurals.main_waiting_count, waiting, waiting), Palette.blocked)
        if (done > 0) Pill(pluralStringResource(R.plurals.main_done_count, done, done), Palette.done)
    }
}

/** The mobile mods from the Mac, one chip each: a tap opens it where the terminal goes. */
@Composable
private fun ModsBar(mods: List<app.rebanho.mods.ModInfo>, open: String?, compact: Boolean, onOpen: (app.rebanho.mods.ModInfo) -> Unit, onNew: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = if (compact) 2.dp else 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        mods.forEach { m ->
            val on = m.name == open
            Row(
                Modifier.clip(rounded(10))
                    .background(if (on) Palette.accent.copy(alpha = 0.2f) else Palette.surface2)
                    .clickable { onOpen(m) }
                    .padding(horizontal = 12.dp, vertical = if (compact) 5.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(m.icon, fontSize = 15.sp)
                Spacer(Modifier.width(6.dp))
                Text(m.title, color = if (on) Palette.accent else Palette.text, fontSize = 14.sp, maxLines = 1, softWrap = false)
            }
        }
        Text(
            if (mods.isEmpty()) stringResource(R.string.main_new_mod) else "＋", color = Palette.muted, fontSize = 14.sp, maxLines = 1, softWrap = false,
            modifier = Modifier.clip(rounded(10)).border(1.dp, Palette.line, rounded(10))
                .clickable { onNew() }.padding(horizontal = 14.dp, vertical = if (compact) 5.dp else 8.dp),
        )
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
private fun TerminalRow(t: Terminal, selected: Boolean, padCursor: Boolean, onOpen: () -> Unit, onInterrupt: () -> Unit, detail: String? = null, dense: Boolean = false) {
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
                .padding(horizontal = 12.dp, vertical = if (dense) 6.dp else 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(t.statusWord)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(t.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                val line = detail ?: t.status?.msg?.takeIf { it.isNotBlank() }
                    ?: (t.foreground?.cwd ?: t.cwd).replace(Regex("^/Users/[^/]+"), "~")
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
            DropdownMenuItem(text = { Text(stringResource(R.string.main_interrupt)) }, onClick = { menu = false; onInterrupt() })
        }
    }
}

/** The link line; a tap lists the saved servers to switch to, and one more to add. */
@Composable
private fun ServerLine(
    link: LinkState,
    servers: List<app.rebanho.data.HostConfig>,
    active: String?,
    onSwitch: (String) -> Unit,
    onAdd: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.clip(rounded(6)).clickable { open = true }.padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // A name the person gave tells two servers on one Mac apart; without one, the Mac's name.
            Box(Modifier.weight(1f, fill = false)) { LinkLine(link, servers.firstOrNull { it.id == active }?.name) }
            Icon(Icons.Default.ArrowDropDown, stringResource(R.string.main_switch_server), tint = Palette.muted, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(open, { open = false }) {
            servers.forEach { sv ->
                DropdownMenuItem(
                    text = { Text(sv.label, fontWeight = if (sv.id == active) FontWeight.SemiBold else FontWeight.Normal) },
                    leadingIcon = { if (sv.id == active) Icon(Icons.Default.Check, null, tint = Palette.accent) else Spacer(Modifier.size(24.dp)) },
                    onClick = { open = false; onSwitch(sv.id) },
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
