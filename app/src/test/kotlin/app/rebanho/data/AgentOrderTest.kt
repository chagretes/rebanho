package app.rebanho.data

import app.rebanho.protocol.Status
import app.rebanho.protocol.Terminal
import kotlin.test.Test
import kotlin.test.assertEquals

class AgentOrderTest {
    private fun agent(addr: String, state: String, ms: Long, parent: String? = null, pinned: Boolean = false, created: Long = 0) = Terminal(
        address = addr, status = Status(state, app = "claude"), statusMs = ms, parent = parent, createdMs = created,
        labels = if (pinned) mapOf("herdr.pinned" to "1") else emptyMap(),
    )

    private fun herd(vararg ts: Terminal, since: Map<String, Long> = emptyMap()): Herd {
        val m = Machine(HostConfig(id = "s"), fleet = FleetUi(terminals = ts.toList()))
        return Herd(listOf(m), since.mapKeys { termKey("s", it.key) })
    }

    private fun order(h: Herd) = h.agentRows.map { "${it.terminal.address}/${it.depth}/${it.section}" }

    @Test fun urgencyThenLastChange() {
        val h = herd(agent("t1", "idle", 50), agent("t2", "working", 10), agent("t3", "blocked", 1), agent("t4", "done", 5), agent("t5", "working", 20))
        assertEquals(listOf("t3/0/NEEDS_YOU", "t4/0/DONE", "t5/0/WORKING", "t2/0/WORKING", "t1/0/IDLE"), order(h))
    }

    @Test fun pinnedFirstAndHelpersUnderTheirAgent() {
        val h = herd(
            agent("t1", "idle", 1), agent("t2", "working", 2), agent("t3", "blocked", 3, parent = "t1"),
            agent("t4", "idle", 4, pinned = true),
        )
        // t1 takes its helper's urgency; the helper sits under it, not in a row of its own.
        assertEquals(listOf("t4/0/PINNED", "t1/0/NEEDS_YOU", "t3/1/NEEDS_YOU", "t2/0/WORKING"), order(h))
    }

    @Test fun helperDoneDoesNotPullParent() {
        val h = herd(agent("t1", "working", 1), agent("t2", "done", 2, parent = "t1"), agent("t3", "working", 3))
        assertEquals(listOf("t3/0/WORKING", "t1/0/WORKING", "t2/1/WORKING"), order(h))
    }

    @Test fun lookingAtDoneKeepsItsPlace() {
        // t1 was done at 10 and turned idle at 99 when looked at: it keeps 10.
        val h = herd(agent("t1", "idle", 99), agent("t2", "idle", 50), since = mapOf("t1" to 10L, "t2" to 50L))
        assertEquals(listOf("t2/0/IDLE", "t1/0/IDLE"), order(h))
    }
}
