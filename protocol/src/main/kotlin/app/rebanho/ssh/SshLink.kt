package app.rebanho.ssh

import app.rebanho.protocol.HcConnection
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.util.OpenSSHPrivateKeyUtil
import org.bouncycastle.crypto.util.OpenSSHPublicKeyUtil
import java.security.SecureRandom
import java.security.MessageDigest
import java.util.Base64

/** The device's own SSH identity: an Ed25519 key pair made on the device. */
class SshIdentity(val privateKey: ByteArray, val publicKey: ByteArray) {
    /** The line to paste into `~/.ssh/authorized_keys`. */
    val authorizedKeysLine: String get() = String(publicKey).trim()

    companion object {
        /** Ed25519 via BouncyCastle, written as OpenSSH's own key format (JSch reads it back). */
        fun generate(comment: String): SshIdentity {
            val gen = Ed25519KeyPairGenerator()
            gen.init(Ed25519KeyGenerationParameters(SecureRandom()))
            val pair = gen.generateKeyPair()
            val priv = pair.private as Ed25519PrivateKeyParameters
            val pub = pair.public as Ed25519PublicKeyParameters
            val blob = OpenSSHPrivateKeyUtil.encodePrivateKey(priv)
            val pem = buildString {
                append("-----BEGIN OPENSSH PRIVATE KEY-----\n")
                Base64.getEncoder().encodeToString(blob).chunked(70).forEach { append(it).append('\n') }
                append("-----END OPENSSH PRIVATE KEY-----\n")
            }
            val pubLine = "ssh-ed25519 " + Base64.getEncoder().encodeToString(OpenSSHPublicKeyUtil.encodePublicKey(pub)) + " " + comment + "\n"
            return SshIdentity(pem.toByteArray(), pubLine.toByteArray())
        }
    }
}

data class SshTarget(
    val host: String,
    val port: Int = 22,
    val user: String,
    /** Run on the server; it must speak herdr-core's API on stdin/stdout. */
    val command: String = DEFAULT_COMMAND,
) {
    companion object {
        /** Non-interactive SSH rarely has ~/.local/bin on PATH, so try both. */
        const val DEFAULT_COMMAND =
            "sh -c 'if command -v hc >/dev/null 2>&1; then exec hc connect; else exec \"\$HOME/.local/bin/hc\" connect; fi'"
    }
}

/** The server's host key, as a person compares it: `SHA256:...`, like `ssh-keygen -lf`. */
data class HostKeySeen(val type: String, val fingerprint: String, val base64: String)

class UnknownHostKeyException(val seen: HostKeySeen) :
    Exception("host key not trusted yet: ${seen.type} ${seen.fingerprint}")

class HostKeyMismatchException(val seen: HostKeySeen, val pinned: String) :
    Exception("HOST KEY CHANGED: ${seen.fingerprint} (expected $pinned)")

/**
 * One SSH session to the machine running herdr-core. Each [openHc] is a new exec channel running
 * `hc connect`, so the event stream and the framed connection never block each other's reads.
 */
class SshLink(
    private val target: SshTarget,
    private val identity: SshIdentity,
    /** Base64 host key accepted before (trust on first use); null to learn it. */
    private val pinnedHostKey: String?,
    /** The account's password, for the one login that installs the key; never stored. */
    private val password: String? = null,
) {
    private var session: Session? = null
    var hostKey: HostKeySeen? = null
        private set

    val isConnected get() = session?.isConnected == true

    fun connect(timeoutMs: Int = 15_000) {
        val jsch = JSch()
        jsch.addIdentity("rebanho", identity.privateKey, identity.publicKey, null)
        var seen: HostKeySeen? = null
        jsch.hostKeyRepository = object : HostKeyRepository {
            override fun check(host: String?, key: ByteArray): Int {
                val b64 = Base64.getEncoder().encodeToString(key)
                seen = HostKeySeen(keyType(key), fingerprint(key), b64)
                return when (pinnedHostKey) {
                    null -> HostKeyRepository.NOT_INCLUDED
                    b64 -> HostKeyRepository.OK
                    else -> HostKeyRepository.CHANGED
                }
            }
            override fun add(hostkey: HostKey?, ui: UserInfo?) {}
            override fun remove(host: String?, type: String?) {}
            override fun remove(host: String?, type: String?, key: ByteArray?) {}
            override fun getKnownHostsRepositoryID() = "rebanho"
            override fun getHostKey(): Array<HostKey> = emptyArray()
            override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
        }
        val s = jsch.getSession(target.user, target.host, target.port)
        s.setConfig("StrictHostKeyChecking", "yes")
        if (password == null) {
            s.setConfig("PreferredAuthentications", "publickey")
        } else {
            // macOS asks for the password through keyboard-interactive; plain password elsewhere.
            s.setConfig("PreferredAuthentications", "keyboard-interactive,password")
            s.setPassword(password)
            // A wrong password shouldn't use up the Mac's tries (sshd allows 6).
            s.setConfig("MaxAuthTries", "2")
            s.userInfo = PasswordAnswers(password)
        }
        s.setServerAliveInterval(keepAliveMs)
        s.setServerAliveCountMax(3)
        try {
            s.connect(timeoutMs)
        } catch (e: com.jcraft.jsch.JSchException) {
            val k = seen
            if (k != null && pinnedHostKey == null) throw UnknownHostKeyException(k)
            if (k != null && pinnedHostKey != k.base64) throw HostKeyMismatchException(k, pinnedHostKey ?: "")
            throw e
        }
        hostKey = seen
        session = s
    }

    /**
     * Adds [line] to the account's `~/.ssh/authorized_keys` (once; nothing if it's already there),
     * creating the folder and file with the permissions sshd insists on.
     */
    fun authorizeKey(line: String) {
        val q = quote(line.trim())
        val f = "\"\$HOME/.ssh/authorized_keys\""
        val script = "umask 077; mkdir -p \"\$HOME/.ssh\" && touch $f && " +
            // A last line without a newline would swallow ours.
            "{ [ ! -s $f ] || [ -z \"\$(tail -c 1 $f)\" ] || echo >> $f; } && " +
            "{ grep -qxF $q $f || printf '%s\\n' $q >> $f; } && chmod 600 $f"
        val r = exec("/bin/sh -c " + quote(script), timeoutMs = 20_000)
        if (r.exit != 0) throw java.io.IOException(r.err.ifBlank { "authorized_keys: exit ${r.exit}" })
    }

    /** A new `hc connect` on its own channel. Call [HcConnection.connect] next. */
    /** [suffix]: shell text appended to the command, such as a filter for its output. */
    fun openHc(name: String, suffix: String = "", onClosed: (Throwable?) -> Unit = {}): HcConnection {
        val s = session ?: error("not connected")
        val ch = s.openChannel("exec") as ChannelExec
        ch.setCommand(target.command + suffix)
        ch.setErrStream(System.err, true)
        val input = ch.inputStream
        val output = ch.outputStream
        ch.connect(10_000)
        return HcConnection(input, output, name) { err ->
            runCatching { ch.disconnect() }
            onClosed(err)
        }
    }

    class ExecResult(val exit: Int, val out: ByteArray, val err: String) {
        val text get() = out.toString(Charsets.UTF_8)
    }

    /**
     * Runs a shell command on the Mac over its own exec channel, feeding it [stdin] and keeping at
     * most [maxBytes] of its output. Gives up after [timeoutMs].
     */
    fun exec(command: String, stdin: ByteArray? = null, timeoutMs: Long = 60_000, maxBytes: Int = 40 * 1024 * 1024): ExecResult {
        val s = session ?: throw java.io.IOException("sem conexão")
        val ch = s.openChannel("exec") as ChannelExec
        ch.setCommand(command)
        val err = java.io.ByteArrayOutputStream()
        ch.setErrStream(err, true)
        val input = ch.inputStream
        val output = ch.outputStream
        ch.connect(10_000)
        val deadline = System.currentTimeMillis() + timeoutMs
        val killer = Thread {
            try {
                while (!ch.isClosed) {
                    if (System.currentTimeMillis() > deadline) { ch.disconnect(); break }
                    Thread.sleep(100)
                }
            } catch (_: InterruptedException) {}
        }.apply { isDaemon = true; start() }
        try {
            if (stdin != null) output.write(stdin)
            output.close()
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = try { input.read(buf) } catch (e: java.io.IOException) { if (ch.isConnected) throw e else -1 }
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > maxBytes) throw java.io.IOException("saída grande demais")
            }
            if (System.currentTimeMillis() > deadline) throw java.io.IOException("demorou demais (${timeoutMs / 1000}s)")
            // The exit status arrives just after the output ends.
            var waited = 0
            while (!ch.isClosed && waited < 2000) { Thread.sleep(20); waited += 20 }
            return ExecResult(ch.exitStatus, out.toByteArray(), err.toString(Charsets.UTF_8.name()))
        } finally {
            killer.interrupt()
            ch.disconnect()
        }
    }

    /**
     * Runs [inner] in the person's login shell, so it sees their PATH (Homebrew, glab, adb...), with
     * the same `VAR=value` settings and hc folder as the configured `hc connect` command: scripts
     * that call `hc` reach the same core this app shows.
     */
    fun loginShell(inner: String): String {
        val words = target.command.trim().split(Regex("\\s+"))
        val env = words.takeWhile { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]*=.*")) }
        val hc = words.drop(env.size).firstOrNull()
        val prefix = buildString {
            env.forEach { append("export ").append(it).append("; ") }
            if (hc != null && hc.startsWith("/")) append("export PATH=").append(quote(hc.substringBeforeLast('/'))).append(":\"\$PATH\"; ")
        }
        return "exec \"\${SHELL:-/bin/zsh}\" -l -c " + quote(prefix + inner)
    }

    /** Reads a file on the Mac (`cat`), up to [maxBytes]; `~/` is the home folder. */
    fun readFile(path: String, maxBytes: Int = 40 * 1024 * 1024): ByteArray {
        val target = if (path.startsWith("~/")) "\"\$HOME\"/" + quote(path.removePrefix("~/")) else quote(path)
        val r = exec("cat -- $target", timeoutMs = 120_000, maxBytes = maxBytes)
        if (r.exit != 0) throw java.io.IOException(r.err.trim().substringAfter("cat: ").ifBlank { "não deu para ler" })
        return r.out
    }

    /**
     * Opens `localhost:<port>` on this phone onto [remotePort] on the computer (its own localhost),
     * through this SSH session: a dev server shows in the phone's browser without being exposed on
     * the network. The same port number when it's free here, so links the server prints still work.
     * Returns the local port; it lasts as long as the session (an existing one is reused).
     */
    fun forward(remotePort: Int): Int {
        val s = session ?: throw java.io.IOException("sem conexão")
        forwards[remotePort]?.let { return it }
        val local = runCatching { s.setPortForwardingL("127.0.0.1", remotePort, "127.0.0.1", remotePort) }
            .getOrElse { s.setPortForwardingL("127.0.0.1", 0, "127.0.0.1", remotePort) }
        forwards[remotePort] = local
        return local
    }

    /** Remote port → local port, for what [forward] opened on this session. */
    val forwards = java.util.concurrent.ConcurrentHashMap<Int, Int>()

    /**
     * How often an idle link checks it's still there. Every check wakes the phone's radio, which
     * then stays on for about ten seconds: in the background, a slower beat saves most of that.
     */
    @Volatile var keepAliveMs: Int = KEEPALIVE_FRONT
        set(value) {
            field = value
            runCatching { session?.setServerAliveInterval(value) }
        }

    fun close() {
        runCatching { session?.disconnect() }
        session = null
        forwards.clear()
    }

    companion object {
        /** With the app on screen: a dead link shows up within a minute. */
        const val KEEPALIVE_FRONT = 15_000
        /** In the background (the app keeps the link for notifications): a gentler beat. */
        const val KEEPALIVE_BACK = 60_000

        /** Single quotes for the shell. */
        fun quote(p: String) = "'" + p.replace("'", "'\\''") + "'"

        /**
         * Android has no JDK 15+ EdDSA/XDH: point JSch at its BouncyCastle implementations.
         * Harmless on a desktop JVM; call once before the first connect.
         */
        fun preferBouncyCastle() {
            JSch.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
            JSch.setConfig("ssh-ed448", "com.jcraft.jsch.bc.SignatureEd448")
            JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
            JSch.setConfig("xdh", "com.jcraft.jsch.bc.XDH")
        }

        fun fingerprint(key: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(key)
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
        }

        fun keyType(key: ByteArray): String {
            if (key.size < 4) return "?"
            val len = ((key[0].toInt() and 0xFF) shl 24) or ((key[1].toInt() and 0xFF) shl 16) or
                ((key[2].toInt() and 0xFF) shl 8) or (key[3].toInt() and 0xFF)
            return if (len in 1..64 && key.size >= 4 + len) String(key, 4, len) else "?"
        }
    }
}

/** Answers sshd's password and keyboard-interactive prompts with one password. */
private class PasswordAnswers(private val password: String) : UserInfo, com.jcraft.jsch.UIKeyboardInteractive {
    override fun getPassphrase(): String? = null
    override fun getPassword(): String = password
    override fun promptPassword(message: String?) = true
    override fun promptPassphrase(message: String?) = false
    override fun promptYesNo(message: String?) = false
    override fun showMessage(message: String?) {}
    override fun promptKeyboardInteractive(destination: String?, name: String?, instruction: String?, prompt: Array<out String>?, echo: BooleanArray?): Array<String> =
        Array(prompt?.size ?: 0) { password }
}
