import Foundation
import SwiftUI

enum LinkState: Equatable {
    case notConfigured
    case idle
    case connecting(attempt: Int)
    case connected(coreName: String)
    case needsHostKey(HostKeySeen)
    case hostKeyChanged(seen: HostKeySeen, pinnedFingerprint: String?)
    case failed(message: String, retryIn: Int)

    var isConnected: Bool { if case .connected = self { return true }; return false }
}

/// A live link to one core: the API (framed, for calls and attach) and who answered.
struct Connection {
    var generation: Int
    var api: HcApi
    var coreName: String
    var ssh: SshLink
}

/// The app's state: which server, the connection to it, and its terminals as spaces and tabs.
@MainActor
final class HerdrStore: ObservableObject {
    let settings = Settings()
    let identity = SshIdentity.loadOrCreate()

    @Published private(set) var link: LinkState = .notConfigured
    @Published private(set) var spaces: [SpaceView] = []
    @Published private(set) var terminals: [Terminal] = []
    @Published private(set) var connection: Connection?
    @Published private(set) var servers: [HostConfig] = []
    @Published private(set) var activeServer: HostConfig?

    private var loop: Task<Void, Never>?
    private var generation = 0
    private var wake: CheckedContinuation<Void, Never>?
    private var home: String?

    init() {
        #if DEBUG
        // Test hook (debug builds only): a server given at launch, and this device's key in the log.
        let env = ProcessInfo.processInfo.environment
        if let json = env["REBANHO_TEST_SERVER"], let c = try? JSONDecoder().decode(HostConfig.self, from: Data(json.utf8)) {
            settings.save(c)
        }
        FileHandle.standardError.write(Data("REBANHO_KEY \(identity.authorizedKeysLine)\n".utf8))
        #endif
        servers = settings.servers
        activeServer = settings.active
        link = activeServer?.isComplete == true ? .idle : .notConfigured
    }

    var isRunning: Bool { loop != nil }

    func start() {
        guard loop == nil, let config = settings.active, config.isComplete else { return }
        loop = Task { [weak self] in await self?.runLoop(config) }
    }

    func stop() {
        loop?.cancel()
        loop = nil
        wake?.resume(); wake = nil
        connection?.ssh.close()
        connection = nil
        link = settings.active?.isComplete == true ? .idle : .notConfigured
    }

    /// Skip the backoff wait (person tapped "try now", app came back).
    func retryNow() {
        if loop == nil { start() } else { wake?.resume(); wake = nil }
    }

    // MARK: servers

    /// Saves a server (new or edited) and connects to it. [trusted]: a host key the person just confirmed.
    func save(_ config: HostConfig, trusted: HostKeySeen? = nil) {
        let old = settings.servers.first { $0.id == config.id }
        let sameServer = old != nil && old!.host == config.host && old!.port == config.port
        let switching = config.id != settings.active?.id
        var c = config
        if let trusted {
            c.pinnedHostKey = trusted.base64; c.pinnedFingerprint = trusted.fingerprint
        } else if sameServer {
            c.pinnedHostKey = old!.pinnedHostKey; c.pinnedFingerprint = old!.pinnedFingerprint
        } else {
            c.pinnedHostKey = nil; c.pinnedFingerprint = nil
        }
        settings.save(c)
        reconnect(otherServer: switching)
    }

    func switchServer(_ id: String) {
        if id == settings.active?.id && isRunning { return }
        settings.activeServerId = id
        reconnect(otherServer: true)
    }

    func removeServer(_ id: String) {
        let wasActive = id == settings.active?.id
        settings.remove(id)
        if wasActive { reconnect(otherServer: true) } else { servers = settings.servers }
    }

    func trustHostKey(_ seen: HostKeySeen) {
        guard var c = settings.active else { return }
        c.pinnedHostKey = seen.base64; c.pinnedFingerprint = seen.fingerprint
        settings.save(c)
        servers = settings.servers; activeServer = c
        stop(); start()
    }

    private func reconnect(otherServer: Bool) {
        stop()
        if otherServer { spaces = []; terminals = [] }
        home = nil
        servers = settings.servers
        activeServer = settings.active
        link = activeServer?.isComplete == true ? .idle : .notConfigured
        start()
    }

    /// Logs in once with the account's password and adds this device's key to its authorized_keys.
    /// Throws `SshError.unknownHostKey` the first time so the person can check the fingerprint;
    /// returns the host key it saw, to pin.
    nonisolated func authorizeWithPassword(_ config: HostConfig, password: String, identity: SshIdentity) async throws -> HostKeySeen {
        let link = SshLink(target: config.target, identity: identity, pinnedHostKey: config.pinnedHostKey, password: password)
        defer { link.close() }
        try await link.connect()
        try await link.authorizeKey(identity.authorizedKeysLine)
        guard let seen = link.hostKey else { throw SshError.notConnected }
        return seen
    }

    // MARK: the connection loop

    private static let backoff = [1, 2, 4, 8, 15, 30]

    private func runLoop(_ config: HostConfig) async {
        var attempt = 0
        while !Task.isCancelled {
            attempt += 1
            link = .connecting(attempt: attempt)
            let ssh = SshLink(target: config.target, identity: identity, pinnedHostKey: config.pinnedHostKey)
            do {
                try await ssh.connect()
                attempt = 0
                try await session(ssh)
            } catch SshError.unknownHostKey(let seen) {
                ssh.close()
                link = .needsHostKey(seen); loop = nil
                return
            } catch SshError.hostKeyChanged(let seen, _) {
                ssh.close()
                link = .hostKeyChanged(seen: seen, pinnedFingerprint: config.pinnedFingerprint); loop = nil
                return
            } catch {
                ssh.close()
                connection = nil
                if Task.isCancelled { return }
                let wait = Self.backoff[min(attempt, Self.backoff.count) - 1]
                link = .failed(message: describe(error), retryIn: wait)
                await sleepOrWake(seconds: wait)
            }
        }
    }

    private func sleepOrWake(seconds: Int) async {
        await withCheckedContinuation { (c: CheckedContinuation<Void, Never>) in
            wake = c
            Task { [weak self] in
                try? await Task.sleep(nanoseconds: UInt64(seconds) * 1_000_000_000)
                await MainActor.run {
                    if let w = self?.wake { self?.wake = nil; w.resume() }
                }
            }
        }
    }

    private func session(_ ssh: SshLink) async throws {
        let events = try await ssh.openHc(name: "events")
        let main = try await ssh.openHc(name: "main")
        defer { events.finish(nil); main.finish(nil); ssh.close() }
        _ = try await events.connect(framed: false)
        let hello = try await main.connect(framed: true)
        let api = HcApi(main)
        let fleet = FleetState()

        // Notifications start flowing before the snapshot; the reducer drops old ones by seq.
        let snap = try await HcApi(events).subscribe()
        fleet.reset(seq: snap.seq, terminals: snap.terminals)
        var layout = try? await api.herdrAppLayout()
        publish(fleet, layout)

        generation += 1
        connection = Connection(generation: generation, api: api, coreName: hello.core.name, ssh: ssh)
        link = .connected(coreName: hello.core.name)

        // The main connection ending also ends the events stream.
        let watcher = Task.detached { await main.waitClosed(); events.finish(nil) }
        defer { watcher.cancel() }
        var layoutTask: Task<Void, Never>?
        for await n in events.notifications {
            if Task.isCancelled { break }
            switch fleet.apply(n) {
            case .layout:
                layoutTask?.cancel()
                layoutTask = Task { [weak self] in
                    try? await Task.sleep(nanoseconds: 250_000_000)
                    if Task.isCancelled { return }
                    if let doc = try? await api.herdrAppLayout() { layout = doc }
                    self?.publish(fleet, layout)
                }
            case .none:
                break
            default:
                publish(fleet, layout)
            }
        }
        layoutTask?.cancel()
        connection = nil
        if Task.isCancelled { return }
        throw SshError.commandFailed(L("core_hc_connection_dropped"))
    }

    private func publish(_ fleet: FleetState, _ layout: HerdrAppDoc?) {
        let all = fleet.terminals
        terminals = all.filter(\.isLive)
        spaces = FleetLayout.group(all, doc: layout, otherName: L("core_other_space"))
    }

    private func describe(_ error: Error) -> String {
        let msg = String(describing: error)
        switch error {
        case SshError.authFailed: return L("core_link_auth_refused")
        default: break
        }
        if msg.localizedCaseInsensitiveContains("timeout") || msg.localizedCaseInsensitiveContains("timed out") { return L("core_link_timeout") }
        if msg.localizedCaseInsensitiveContains("refused") { return L("core_link_refused") }
        if msg.localizedCaseInsensitiveContains("resolve") || msg.localizedCaseInsensitiveContains("nodename") { return L("core_link_unknown_host") }
        return (error as? LocalizedError)?.errorDescription ?? msg
    }

    // MARK: new spaces and tabs

    private func requireApi() throws -> HcApi {
        guard let api = connection?.api else { throw SshError.commandFailed(L("core_not_connected")) }
        return api
    }

    /// Makes a space with one tab. With the Herdr window showing this core, the window makes it;
    /// otherwise a terminal labelled into a new space. Returns the new terminal's address.
    func newSpace(name: String, folder: String, command: String) async throws -> String? {
        let api = try requireApi()
        let dir = try await expand(api, folder)
        let before = Set(terminals.map(\.address))
        let n = name.trimmingCharacters(in: .whitespaces)
        if settings.active?.windowShowsCore == true {
            var args: [String: JSONValue] = ["focus": .bool(false)]
            if !n.isEmpty { args["name"] = .string(n) }
            if let dir { args["folder"] = .string(dir) }
            if let argv = splitCommand(command) { args["argv"] = .array(argv.map { .string($0) }) }
            if await window(api, "space.new", args) { return await waitForNew(before) }
        }
        let spaceId = "rb" + newServerId().dropFirst()
        let tabId = "rt" + newServerId().dropFirst()
        let line = command.trimmingCharacters(in: .whitespaces)
        let whereLabel = n.isEmpty ? (dir.map { ($0 as NSString).lastPathComponent } ?? "~") : n
        return try await api.run(cwd: dir, labels: ["herdr.space": spaceId, "herdr.tab": tabId, "where": whereLabel], line: line.isEmpty ? nil : line).address
    }

    /// Makes a tab in [space], starting where the space's terminals start.
    func newTab(in space: SpaceView, name: String, command: String) async throws -> String? {
        let api = try requireApi()
        let dir = space.folder.isEmpty ? space.terminals.first?.cwd : space.folder
        let before = Set(terminals.map(\.address))
        let n = name.trimmingCharacters(in: .whitespaces)
        if settings.active?.windowShowsCore == true {
            var args: [String: JSONValue] = ["space": .string(space.id), "focus": .bool(false)]
            if !n.isEmpty { args["name"] = .string(n) }
            if let dir { args["folder"] = .string(dir) }
            if let argv = splitCommand(command) { args["argv"] = .array(argv.map { .string($0) }) }
            if await window(api, "tab.new", args) { return await waitForNew(before) }
        }
        let tabId = "rt" + newServerId().dropFirst()
        let line = command.trimmingCharacters(in: .whitespaces)
        let whereLabel = [space.name, n].filter { !$0.isEmpty }.joined(separator: " / ")
        return try await api.run(cwd: dir, labels: ["herdr.space": space.id, "herdr.tab": tabId, "where": whereLabel], line: line.isEmpty ? nil : line).address
    }

    /// Runs `herdr-app do <command> <json>` on the machine; false when there's no window (or no Herdr).
    private func window(_ api: HcApi, _ command: String, _ args: [String: JSONValue]) async -> Bool {
        let script = "h=$(command -v herdr-app 2>/dev/null) || h=\"$HOME/.local/bin/herdr-app\"; " +
            "[ -x \"$h\" ] || exit 127; exec \"$h\" do \"$1\" \"$2\""
        guard let json = try? String(decoding: JSONEncoder().encode(JSONValue.object(args)), as: UTF8.self),
              let out = try? await api.exec(["sh", "-c", script, "sh", command, json], timeoutSeconds: 20) else { return false }
        return out.ok && !out.stdout.trimmingCharacters(in: .whitespaces).hasPrefix("{\"error\"")
    }

    /// The terminal the window just made: the first new address within a few seconds.
    private func waitForNew(_ before: Set<String>) async -> String? {
        for _ in 0..<40 {
            if let t = terminals.first(where: { !before.contains($0.address) }) { return t.address }
            try? await Task.sleep(nanoseconds: 200_000_000)
        }
        return nil
    }

    private func expand(_ api: HcApi, _ folder: String) async throws -> String? {
        let f = folder.trimmingCharacters(in: .whitespaces)
        if f.isEmpty { return nil }
        if f != "~" && !f.hasPrefix("~/") { return f }
        if home == nil { home = try await api.exec(["sh", "-c", "printf %s \"$HOME\""]).stdout.trimmingCharacters(in: .whitespacesAndNewlines) }
        return home! + f.dropFirst()
    }

    func rememberTerminal(_ address: String?) {
        if let id = settings.active?.id { settings.setLastTerminal(id, address) }
    }
}
