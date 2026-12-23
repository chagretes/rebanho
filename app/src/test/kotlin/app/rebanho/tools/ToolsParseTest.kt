package app.rebanho.tools

import app.rebanho.term.SlashCommand
import app.rebanho.term.SlashCommands
import kotlin.test.Test
import kotlin.test.assertEquals

class ToolsParseTest {
    @Test
    fun slashCommandsFromTheComputer() {
        val found = SlashCommands.parse("/deploy\tShip it\n/review\t>-\n/prompts:fix\t\"Fix the build\"\nnoise\n/deploy\tdup\n")
        assertEquals(listOf(SlashCommand("/deploy", "Ship it"), SlashCommand("/review", ""), SlashCommand("/prompts:fix", "Fix the build")), found)
    }

    @Test
    fun slashMatchesByStartThenAnywhere() {
        val all = listOf(SlashCommand("/compact"), SlashCommand("/context"), SlashCommand("/review"), SlashCommand("/security-review"))
        assertEquals(listOf("/compact", "/context"), SlashCommands.matches("/co", all).map { it.name })
        assertEquals(listOf("/review", "/security-review"), SlashCommands.matches("/rev", all).map { it.name })
        assertEquals(listOf("/security-review"), SlashCommands.matches("/sec", all).map { it.name })
        assertEquals(listOf("/review", "/security-review"), SlashCommands.matches("/view", all).map { it.name })
    }

    @Test
    fun portsSkipSystemOnesAndRepeats() {
        val ports = MachineTools.parsePorts("5173 node\n5173 node\n631 cupsd\n3000 ruby\ngarbage\n")
        assertEquals(listOf(Listening(3000, "ruby"), Listening(5173, "node")), ports)
    }

    @Test
    fun usageRows() {
        val rows = MachineTools.parseUsage("-Users-me-Codes-app\t2026-12-23\tclaude-opus-5-5\t10\t20\t30\t40\nbad line\n")
        assertEquals(1, rows.size)
        assertEquals(100L, rows[0].total)
        // UTC hours folded into the local day: 01h UTC on the 24th is still the 23rd in São Paulo.
        val sp = java.time.ZoneId.of("America/Sao_Paulo")
        val byDay = MachineTools.parseUsage("p\t2026-12-23T15\tm\t1\t0\t0\t0\np\t2026-12-24T01\tm\t2\t0\t0\t0\np\t2026-12-24T05\tm\t4\t0\t0\t0\n", sp)
        assertEquals(listOf("2026-12-23" to 3L, "2026-12-24" to 4L), byDay.map { it.day to it.input })
        assertEquals("-Users-me-Codes-app", MachineTools.projectDir("/Users/me/Codes/app"))
        assertEquals("-Users-me-my-app-v1-2", MachineTools.projectDir("/Users/me/my.app/v1.2"))
    }
}
