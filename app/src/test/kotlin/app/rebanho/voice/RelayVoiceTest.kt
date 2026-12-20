package app.rebanho.voice

import app.rebanho.protocol.HcApi
import app.rebanho.protocol.HcConnection
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A relayed turn against a real herdr-core: set REBANHO_RELAY_SESSION to a throwaway HC_SESSION (never
 * the one in use). A fake agent answers the voice prompt; the mod's halves are stand-ins that keep what
 * the relay hands them. The screen is printed for the mod's own parser (`voice.answer`).
 */
class RelayVoiceTest {
    private val session = System.getenv("REBANHO_RELAY_SESSION")
    private val hc = System.getProperty("user.home") + "/.local/bin/hc"

    private class Halves(val prompt: String) : VoiceHalves {
        var status = ""
        var screen = ""
        override suspend fun hear(wav: ByteArray, lang: String) = VoiceClient.Heard("qual o status?", prompt, prompt.lineSequence().first().take(24), "depois.]")
        override suspend fun answer(heard: VoiceClient.Heard, status: String, screen: String, message: String?, lang: String): VoiceReply {
            this.status = status
            this.screen = screen
            return VoiceReply(heard.transcript, status, "", "", ByteArray(0))
        }
        override suspend fun warm(terminal: String) = null
    }

    @Test
    fun relayedTurn(): Unit = runBlocking {
        if (session.isNullOrBlank() || !File(hc).canExecute()) {
            println("skipped: REBANHO_RELAY_SESSION not set")
            return@runBlocking
        }
        val agent = File.createTempFile("fake-agent", ".sh").apply {
            writeText(
                """
                #!/bin/bash
                printf '\033]7501;state=idle:app=claude:msg=\033\\'
                while IFS= read -r line; do
                  case "${'$'}line" in *"depois.]"*)
                    printf '\033]7501;state=working:app=claude:msg=\033\\'; sleep 3
                    printf '⏺ Tudo certo por aqui.\n---\nTrês testes passaram.\n'
                    printf '\033]7501;state=idle:app=claude:msg=\033\\';;
                  esac
                done
                """.trimIndent() + "\n"
            )
            setExecutable(true)
        }
        val p = ProcessBuilder(hc, "connect").apply { environment()["HC_SESSION"] = session }
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val conn = HcConnection(p.inputStream, p.outputStream)
        try {
            withTimeout(120_000) {
                conn.connect(framed = false)
                val api = HcApi(conn)
                val t = api.run(listOf(agent.path))
                Thread.sleep(1500)
                val prompt = "🎙 qual o status?\n\n[modo voz: responda em português. Se houver mais, coloque uma linha só com --- e os detalhes depois.]"
                val halves = Halves(prompt)
                val reply = RelayVoice(halves, api).turn(t.address, ByteArray(10), "pt")
                println("status=${halves.status}\n--- screen ---\n${halves.screen}\n--- end ---")
                File(System.getProperty("java.io.tmpdir"), "relay-screen.txt").writeText(halves.screen)
                assertEquals("done", reply.status)
                assertTrue("Tudo certo por aqui." in halves.screen)
                assertTrue("🎙 qual o status?" in halves.screen)
                runCatching { api.kill(t.address) }
            }
        } finally {
            conn.close()
            p.destroy()
            agent.delete()
        }
    }
}
