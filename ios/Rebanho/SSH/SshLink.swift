import CryptoKit
import Foundation
import NIOCore
import NIOPosix
import NIOSSH

/// Where to connect and what to run there.
struct SshTarget: Equatable {
    var host: String
    var port: Int
    var user: String
    /// The command that starts `hc connect` on the computer.
    var command: String

    static let defaultCommand =
        "sh -c 'if command -v hc >/dev/null 2>&1; then exec hc connect; else exec \"$HOME/.local/bin/hc\" connect; fi'"
}

/// A host key as seen on the wire: its type, `SHA256:` fingerprint and base64 blob (what gets pinned).
struct HostKeySeen: Equatable, Hashable {
    var type: String
    var fingerprint: String
    var base64: String

    init(type: String, fingerprint: String, base64: String) {
        self.type = type
        self.fingerprint = fingerprint
        self.base64 = base64
    }

    init(_ key: NIOSSHPublicKey) {
        let parts = String(openSSHPublicKey: key).split(separator: " ")
        type = parts.first.map(String.init) ?? "?"
        base64 = parts.count > 1 ? String(parts[1]) : ""
        fingerprint = Self.fingerprint(base64)
    }

    /// OpenSSH's `SHA256:` fingerprint of a base64 key blob.
    static func fingerprint(_ base64: String) -> String {
        guard let blob = Data(base64Encoded: base64) else { return "?" }
        let digest = Data(SHA256.hash(data: blob)).base64EncodedString().replacingOccurrences(of: "=", with: "")
        return "SHA256:\(digest)"
    }
}

enum SshError: LocalizedError {
    case unknownHostKey(HostKeySeen)
    case hostKeyChanged(seen: HostKeySeen, pinned: String)
    case authFailed
    case notConnected
    case commandFailed(String)

    var errorDescription: String? {
        switch self {
        case .unknownHostKey: return "unknown host key"
        case .hostKeyChanged: return "host key changed"
        case .authFailed: return "Auth fail"
        case .notConnected: return "not connected"
        case .commandFailed(let m): return m
        }
    }
}

/// One SSH connection to the computer: `hc connect` channels and short commands go over it.
final class SshLink: @unchecked Sendable {
    private let target: SshTarget
    private let identity: SshIdentity
    /// Base64 host key accepted before (trust on first use); nil to learn it.
    private let pinnedHostKey: String?
    /// The account's password, for the one login that installs the key; never stored.
    private let password: String?
    private var channel: Channel?
    private let lock = NSLock()
    private(set) var hostKey: HostKeySeen?

    init(target: SshTarget, identity: SshIdentity, pinnedHostKey: String?, password: String? = nil) {
        self.target = target
        self.identity = identity
        self.pinnedHostKey = pinnedHostKey
        self.password = password
    }

    var isConnected: Bool { lock.withLock { channel?.isActive ?? false } }

    /// Connects and logs in. Throws `SshError.unknownHostKey` the first time (to ask the person),
    /// `.hostKeyChanged` when the key differs from the pinned one, `.authFailed` when refused.
    func connect(timeoutSeconds: Int64 = 15) async throws {
        let hostCheck = HostKeyCheck(pinned: pinnedHostKey)
        let auth = UserAuth(user: target.user, key: identity.nioKey, password: password)
        let ready = ReadyHandler()
        let bootstrap = ClientBootstrap(group: MultiThreadedEventLoopGroup.singleton)
            .connectTimeout(.seconds(timeoutSeconds))
            .channelOption(ChannelOptions.socketOption(.so_keepalive), value: 1)
            .channelInitializer { ch in
                ch.eventLoop.makeCompletedFuture {
                    let ssh = NIOSSHHandler(
                        role: .client(.init(userAuthDelegate: auth, serverAuthDelegate: hostCheck)),
                        allocator: ch.allocator,
                        inboundChildChannelInitializer: nil
                    )
                    try ch.pipeline.syncOperations.addHandlers([ssh, ready])
                    ready.promise = ch.eventLoop.makePromise(of: Void.self)
                }
            }
        let ch: Channel
        do {
            ch = try await bootstrap.connect(host: target.host, port: target.port).get()
        } catch {
            throw error
        }
        do {
            try await withTimeout(seconds: timeoutSeconds, on: ch) { try await ready.promise!.futureResult.get() }
        } catch {
            ch.close(promise: nil)
            if let seen = hostCheck.seen {
                if pinnedHostKey == nil { throw SshError.unknownHostKey(seen) }
                if pinnedHostKey != seen.base64 { throw SshError.hostKeyChanged(seen: seen, pinned: pinnedHostKey ?? "") }
            }
            if auth.gaveUp { throw SshError.authFailed }
            throw error
        }
        hostKey = hostCheck.seen
        lock.withLock { channel = ch }
    }

    private func withTimeout(seconds: Int64, on ch: Channel, _ body: @escaping () async throws -> Void) async throws {
        let timer = ch.eventLoop.scheduleTask(in: .seconds(seconds)) { ch.close(promise: nil) }
        defer { timer.cancel() }
        try await body()
    }

    /// The SSH connection's own end (dropped network, computer asleep).
    func waitClosed() async {
        guard let ch = lock.withLock({ channel }) else { return }
        try? await ch.closeFuture.get()
    }

    func close() {
        lock.withLock { channel }?.close(promise: nil)
    }

    // MARK: channels

    private func sshHandler() async throws -> (Channel, NIOSSHHandler) {
        guard let ch = lock.withLock({ channel }), ch.isActive else { throw SshError.notConnected }
        let handler = try await ch.pipeline.handler(type: NIOSSHHandler.self).get()
        return (ch, handler)
    }

    /// Runs [command] on its own exec channel; [onData]/[onClose] see what it prints and when it ends.
    private func openExec(_ command: String, onData: @escaping (Data) -> Void, onStderr: @escaping (Data) -> Void = { _ in },
                          onExit: @escaping (Int) -> Void = { _ in }, onClose: @escaping (Error?) -> Void) async throws -> Channel {
        let (ch, ssh) = try await sshHandler()
        let promise = ch.eventLoop.makePromise(of: Channel.self)
        ch.eventLoop.execute {
            ssh.createChannel(promise, channelType: .session) { child, type in
                guard type == .session else { return child.eventLoop.makeFailedFuture(SshError.commandFailed("bad channel")) }
                let handler = ExecHandler(command: command, onData: onData, onStderr: onStderr, onExit: onExit, onClose: onClose)
                return child.setOption(ChannelOptions.allowRemoteHalfClosure, value: true).flatMap {
                    child.pipeline.addHandler(handler)
                }
            }
        }
        let child = try await promise.futureResult.get()
        return child
    }

    /// A new `hc connect` on its own channel. Call `HcConnection.connect` next.
    func openHc(name: String) async throws -> HcConnection {
        let box = ChannelBox()
        let conn = HcConnection(name: name) { bytes in
            guard let child = box.channel else { return }
            var buf = child.allocator.buffer(capacity: bytes.count)
            buf.writeBytes(bytes)
            child.writeAndFlush(SSHChannelData(type: .channel, data: .byteBuffer(buf)), promise: nil)
        }
        let stderr = StderrTail()
        let child = try await openExec(
            target.command,
            onData: { conn.feed($0) },
            onStderr: { stderr.append($0) },
            onClose: { error in
                conn.finish(error ?? stderr.text.map { SshError.commandFailed($0) })
            }
        )
        box.channel = child
        return conn
    }

    struct ExecResult {
        var exit: Int
        var out: Data
        var err: String
        var text: String { String(decoding: out, as: UTF8.self) }
    }

    /// Runs a shell command on the computer, feeding it [stdin]; gives up after [timeoutSeconds].
    func exec(_ command: String, stdin: Data? = nil, timeoutSeconds: Int64 = 60) async throws -> ExecResult {
        let collector = ExecCollector()
        let child = try await openExec(
            command,
            onData: { collector.out($0) },
            onStderr: { collector.err($0) },
            onExit: { collector.exit($0) },
            onClose: { collector.closed($0) }
        )
        if let stdin, !stdin.isEmpty {
            var buf = child.allocator.buffer(capacity: stdin.count)
            buf.writeBytes(stdin)
            try await child.writeAndFlush(SSHChannelData(type: .channel, data: .byteBuffer(buf)))
        }
        try? await child.close(mode: .output)
        let timer = child.eventLoop.scheduleTask(in: .seconds(timeoutSeconds)) { child.close(promise: nil) }
        defer { timer.cancel() }
        return try await collector.result()
    }

    /// Adds [line] to the account's `~/.ssh/authorized_keys` (once; nothing if it's already there),
    /// creating the folder and file with the permissions sshd insists on.
    func authorizeKey(_ line: String) async throws {
        let q = Self.quote(line.trimmingCharacters(in: .whitespacesAndNewlines))
        let f = "\"$HOME/.ssh/authorized_keys\""
        let script = "umask 077; mkdir -p \"$HOME/.ssh\" && touch \(f) && " +
            // A last line without a newline would swallow ours.
            "{ [ ! -s \(f) ] || [ -z \"$(tail -c 1 \(f))\" ] || echo >> \(f); } && " +
            "{ grep -qxF \(q) \(f) || printf '%s\\n' \(q) >> \(f); } && chmod 600 \(f)"
        let r = try await exec("/bin/sh -c " + Self.quote(script), timeoutSeconds: 20)
        if r.exit != 0 { throw SshError.commandFailed(r.err.isEmpty ? "authorized_keys: exit \(r.exit)" : r.err) }
    }

    static func quote(_ s: String) -> String { "'" + s.replacingOccurrences(of: "'", with: "'\\''") + "'" }
}

// MARK: - NIO pieces

/// Pins the host key: accepts only the pinned one, and remembers what it saw.
private final class HostKeyCheck: NIOSSHClientServerAuthenticationDelegate, @unchecked Sendable {
    let pinned: String?
    private(set) var seen: HostKeySeen?
    init(pinned: String?) { self.pinned = pinned }

    func validateHostKey(hostKey: NIOSSHPublicKey, validationCompletePromise: EventLoopPromise<Void>) {
        let s = HostKeySeen(hostKey)
        seen = s
        if let pinned, pinned == s.base64 {
            validationCompletePromise.succeed(())
        } else {
            validationCompletePromise.fail(pinned == nil ? SshError.unknownHostKey(s) : SshError.hostKeyChanged(seen: s, pinned: pinned!))
        }
    }
}

/// Offers the device key; with a password (the one-time setup), the password instead.
private final class UserAuth: NIOSSHClientUserAuthenticationDelegate, @unchecked Sendable {
    let user: String
    let key: NIOSSHPrivateKey
    let password: String?
    private var tried = false
    private(set) var gaveUp = false

    init(user: String, key: NIOSSHPrivateKey, password: String?) {
        self.user = user
        self.key = key
        self.password = password
    }

    func nextAuthenticationType(availableMethods: NIOSSHAvailableUserAuthenticationMethods,
                                nextChallengePromise: EventLoopPromise<NIOSSHUserAuthenticationOffer?>) {
        // One try: a second call means the computer refused it.
        if tried { gaveUp = true; nextChallengePromise.fail(SshError.authFailed); return }
        tried = true
        if let password {
            guard availableMethods.contains(.password) else { gaveUp = true; nextChallengePromise.fail(SshError.authFailed); return }
            nextChallengePromise.succeed(.init(username: user, serviceName: "", offer: .password(.init(password: password))))
        } else {
            guard availableMethods.contains(.publicKey) else { gaveUp = true; nextChallengePromise.fail(SshError.authFailed); return }
            nextChallengePromise.succeed(.init(username: user, serviceName: "", offer: .privateKey(.init(privateKey: key))))
        }
    }
}

/// Completes when the login went through, or fails with what stopped it.
private final class ReadyHandler: ChannelInboundHandler, @unchecked Sendable {
    typealias InboundIn = Any
    var promise: EventLoopPromise<Void>?

    func userInboundEventTriggered(context: ChannelHandlerContext, event: Any) {
        if event is UserAuthSuccessEvent { promise?.succeed(()) }
        context.fireUserInboundEventTriggered(event)
    }

    func errorCaught(context: ChannelHandlerContext, error: Error) {
        promise?.fail(error)
        context.close(promise: nil)
    }

    func channelInactive(context: ChannelHandlerContext) {
        promise?.fail(SshError.notConnected)
        context.fireChannelInactive()
    }
}

/// One exec channel: sends the command, hands over its output, reports the end.
private final class ExecHandler: ChannelDuplexHandler, @unchecked Sendable {
    typealias InboundIn = SSHChannelData
    typealias OutboundIn = SSHChannelData
    typealias OutboundOut = SSHChannelData

    let command: String
    let onData: (Data) -> Void
    let onStderr: (Data) -> Void
    let onExit: (Int) -> Void
    let onClose: (Error?) -> Void
    private var error: Error?
    private var reported = false

    init(command: String, onData: @escaping (Data) -> Void, onStderr: @escaping (Data) -> Void,
         onExit: @escaping (Int) -> Void, onClose: @escaping (Error?) -> Void) {
        self.command = command
        self.onData = onData
        self.onStderr = onStderr
        self.onExit = onExit
        self.onClose = onClose
    }

    func handlerAdded(context: ChannelHandlerContext) {
        let request = SSHChannelRequestEvent.ExecRequest(command: command, wantReply: true)
        context.triggerUserOutboundEvent(request).whenFailure { [weak self] err in
            self?.error = err
            context.close(promise: nil)
        }
    }

    func channelRead(context: ChannelHandlerContext, data: NIOAny) {
        let msg = unwrapInboundIn(data)
        guard case .byteBuffer(var buf) = msg.data, let bytes = buf.readBytes(length: buf.readableBytes) else { return }
        if msg.type == .channel { onData(Data(bytes)) } else if msg.type == .stdErr { onStderr(Data(bytes)) }
    }

    func userInboundEventTriggered(context: ChannelHandlerContext, event: Any) {
        switch event {
        case let status as SSHChannelRequestEvent.ExitStatus:
            onExit(status.exitStatus)
        case is ChannelFailureEvent:
            error = SshError.commandFailed("exec refused")
            context.close(promise: nil)
        default:
            context.fireUserInboundEventTriggered(event)
        }
    }

    func errorCaught(context: ChannelHandlerContext, error: Error) {
        self.error = error
        context.close(promise: nil)
    }

    func channelInactive(context: ChannelHandlerContext) {
        if !reported { reported = true; onClose(error) }
        context.fireChannelInactive()
    }
}

private final class ChannelBox: @unchecked Sendable {
    private let lock = NSLock()
    private var _channel: Channel?
    var channel: Channel? {
        get { lock.withLock { _channel } }
        set { lock.withLock { _channel = newValue } }
    }
}

/// The last bit of stderr, to explain a command that died (hc missing, say).
private final class StderrTail: @unchecked Sendable {
    private let lock = NSLock()
    private var data = Data()
    func append(_ d: Data) { lock.withLock { data.append(d); if data.count > 4096 { data = data.suffix(4096) } } }
    var text: String? {
        let s = lock.withLock { String(decoding: data, as: UTF8.self) }.trimmingCharacters(in: .whitespacesAndNewlines)
        return s.isEmpty ? nil : s
    }
}

private final class ExecCollector: @unchecked Sendable {
    private let lock = NSLock()
    private var stdout = Data()
    private var stderr = Data()
    private var code: Int?
    private var done: Result<SshLink.ExecResult, Error>?
    private var waiter: CheckedContinuation<SshLink.ExecResult, Error>?

    func out(_ d: Data) { lock.withLock { stdout.append(d) } }
    func err(_ d: Data) { lock.withLock { stderr.append(d) } }
    func exit(_ c: Int) { lock.withLock { code = c } }

    func closed(_ error: Error?) {
        let (w, r) = lock.withLock { () -> (CheckedContinuation<SshLink.ExecResult, Error>?, Result<SshLink.ExecResult, Error>) in
            let r: Result<SshLink.ExecResult, Error> = if let error, code == nil {
                .failure(error)
            } else {
                .success(.init(exit: code ?? -1, out: stdout, err: String(decoding: stderr, as: UTF8.self)))
            }
            done = r
            let w = waiter; waiter = nil
            return (w, r)
        }
        w?.resume(with: r)
    }

    func result() async throws -> SshLink.ExecResult {
        try await withCheckedThrowingContinuation { c in
            let r = lock.withLock { () -> Result<SshLink.ExecResult, Error>? in
                if let done { return done }
                waiter = c
                return nil
            }
            if let r { c.resume(with: r) }
        }
    }
}
