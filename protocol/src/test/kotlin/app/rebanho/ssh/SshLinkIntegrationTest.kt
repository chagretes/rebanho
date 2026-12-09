package app.rebanho.ssh

import app.rebanho.protocol.HcApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Runs a throwaway sshd on a free port that trusts only a freshly generated key (no change to the
 * system's SSH setup), then speaks to herdr-core through it exactly as the phone will.
 */
class SshLinkIntegrationTest {
    private val sshd = File("/usr/sbin/sshd")
    private val enabled = System.getProperty("hc.integration") == "true" && sshd.exists() &&
        File(System.getProperty("user.home") + "/.local/bin/hc").canExecute()

    @Test
    fun hcOverSsh() = runBlocking {
        if (!enabled) {
            println("skipped: no sshd or hc")
            return@runBlocking
        }
        val dir = Files.createTempDirectory("rebanho-sshd").toFile()
        val identity = SshIdentity.generate("rebanho-test")
        val authorized = File(dir, "authorized_keys").apply { writeText(identity.authorizedKeysLine + "\n") }
        val hostKey = File(dir, "host_ed25519")
        ProcessBuilder("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", hostKey.path).start().waitFor()
        val port = ServerSocket(0).use { it.localPort }
        val config = File(dir, "sshd_config").apply {
            writeText(
                """
                Port $port
                ListenAddress 127.0.0.1
                HostKey ${hostKey.path}
                PidFile ${dir.path}/sshd.pid
                AuthorizedKeysFile ${authorized.path}
                PasswordAuthentication no
                KbdInteractiveAuthentication no
                UsePAM no
                StrictModes no
                """.trimIndent() + "\n"
            )
        }
        val server = ProcessBuilder(sshd.path, "-D", "-e", "-f", config.path)
            .redirectErrorStream(true).redirectOutput(File(dir, "sshd.log")).start()
        try {
            for (i in 0 until 50) {
                if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) break
                Thread.sleep(100)
            }
            val user = System.getProperty("user.name")
            val target = SshTarget("127.0.0.1", port, user)

            // First contact: the host key is unknown and must be shown to a person.
            val unknown = assertFailsWith<UnknownHostKeyException> { SshLink(target, identity, null).connect() }
            println("host key ${unknown.seen.type} ${unknown.seen.fingerprint}")

            val link = SshLink(target, identity, unknown.seen.base64)
            link.connect()
            try {
                withTimeout(30_000) {
                    val events = link.openHc("events")
                    val main = link.openHc("main")
                    events.connect(framed = false)
                    val hello = main.connect(framed = true)
                    println("over ssh: core ${hello.core.name}, framed=${hello.framed}")
                    val terminals = HcApi(main).list()
                    println("over ssh: ${terminals.size} terminals")
                    val snap = HcApi(events).subscribe()
                    assertTrue(snap.seq >= 0)
                    events.close(); main.close()
                }
            } finally {
                link.close()
            }

            // A different pinned key is refused loudly.
            assertFailsWith<HostKeyMismatchException> { SshLink(target, identity, "AAAA").connect() }
        } finally {
            server.destroy()
            println(File(dir, "sshd.log").readText().lines().takeLast(5).joinToString("\n"))
            dir.deleteRecursively()
        }
    }
}
