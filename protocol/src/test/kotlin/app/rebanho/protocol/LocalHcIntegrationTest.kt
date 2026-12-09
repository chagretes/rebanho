package app.rebanho.protocol

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Talks to this machine's herdr-core through `hc connect`, the same pipe the phone opens over SSH.
 * Creates one throwaway terminal running `cat` and removes it at the end.
 */
class LocalHcIntegrationTest {
    private val enabled = System.getProperty("hc.integration") == "true" && hcPath() != null

    private fun hcPath(): String? =
        listOf(System.getProperty("user.home") + "/.local/bin/hc", "/opt/homebrew/bin/hc", "/usr/local/bin/hc")
            .firstOrNull { File(it).canExecute() }

    private fun open(framed: Boolean): Pair<HcConnection, Process> {
        val p = ProcessBuilder(hcPath()!!, "connect").redirectError(ProcessBuilder.Redirect.INHERIT).start()
        return HcConnection(p.inputStream, p.outputStream, name = if (framed) "framed" else "plain") to p
    }

    @Test
    fun endToEnd() = runBlocking {
        if (!enabled) {
            println("skipped: no local hc")
            return@runBlocking
        }
        withTimeout(60_000) {
            val (events, p1) = open(framed = false)
            val (main, p2) = open(framed = true)
            try {
                val hello = events.connect(framed = false)
                println("core ${hello.core.name}, features ${hello.features}")
                main.connect(framed = true)
                val api = HcApi(main)
                val ev = HcApi(events)

                val listed = api.list()
                println("${listed.size} live terminals")
                val layout = api.herdrAppLayout()
                println("layout spaces: ${layout?.spaces?.size}")
                val spaces = FleetLayout.group(listed, layout)
                spaces.forEach { s -> println(" - ${s.name}: ${s.tabs.joinToString { "${it.name}(${it.terminals.size})" }}") }

                val fleet = FleetState()
                val snap = ev.subscribe()
                fleet.reset(snap.seq, snap.terminals)
                val createdSeen = async {
                    events.notifications.first {
                        it.method == "event" && (it.params["type"].toString().trim('"') == "created")
                    }
                }

                val name = "rebanho-test-${System.currentTimeMillis() % 100000}"
                val t = api.run(listOf("cat"), cwd = System.getProperty("java.io.tmpdir"), name = name, labels = mapOf("rebanho" to "test"))
                println("ran ${t.address} ($name)")
                try {
                    val created = createdSeen.await()
                    fleet.apply(created)
                    assertTrue(fleet.terminals.any { it.name == name }, "fleet saw the new terminal")

                    // Attach, type, read the echo back from the stream.
                    val received = StringBuilder()
                    val echoed = CompletableDeferred<Unit>()
                    val closed = CompletableDeferred<JsonObject?>()
                    val stream = api.attach(t.address, cols = 100, rows = 30, history = 0, sink = object : StreamSink {
                        override fun onData(bytes: ByteArray) {
                            synchronized(received) {
                                received.append(String(bytes))
                                if (received.contains("rebanho-ok")) echoed.complete(Unit)
                            }
                        }
                        override fun onClose(reason: JsonObject?) { closed.complete(reason) }
                    })
                    stream.resize(100, 30)
                    stream.write("rebanho-ok\r".toByteArray())
                    echoed.await()
                    println("echo arrived over the attach stream")

                    // A pasted image lands beside the terminal.
                    val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
                    val put = api.put(t.address, "foto.png", png)
                    println("put -> ${put.path}")
                    assertEquals(8, put.bytes)
                    assertTrue(File(put.path).exists())

                    api.keys(t.address, listOf("ctrl+d"))
                    val reason = closed.await()
                    println("stream closed: $reason")
                } finally {
                    runCatching { api.kill(t.address) }
                    runCatching { api.rm(t.address) }
                }
            } finally {
                events.close(); main.close(); p1.destroy(); p2.destroy()
            }
        }
    }
}
