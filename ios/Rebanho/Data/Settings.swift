import Foundation

/// A localized string from Localizable.xcstrings (keys shared with the Android app).
func L(_ key: String) -> String {
    String(localized: String.LocalizationValue(key))
}

func L(_ key: String, _ args: CVarArg...) -> String {
    String(format: L(key), arguments: args)
}

/// One computer the app connects to.
struct HostConfig: Codable, Equatable, Identifiable {
    var id: String = newServerId()
    /// What the person calls it; empty: user@host.
    var name: String = ""
    var host: String = ""
    var port: Int = 22
    var user: String = ""
    var command: String = SshTarget.defaultCommand
    /// Base64 host key accepted on first contact.
    var pinnedHostKey: String?
    var pinnedFingerprint: String?

    var isComplete: Bool { !host.trimmingCharacters(in: .whitespaces).isEmpty && !user.trimmingCharacters(in: .whitespaces).isEmpty }
    var label: String {
        if !name.trimmingCharacters(in: .whitespaces).isEmpty { return name }
        return user.isEmpty ? host : "\(user)@\(host)"
    }
    var target: SshTarget {
        SshTarget(
            host: host.trimmingCharacters(in: .whitespaces), port: port, user: user.trimmingCharacters(in: .whitespaces),
            command: command.trimmingCharacters(in: .whitespaces).isEmpty ? SshTarget.defaultCommand : command
        )
    }

    /// Whether the Herdr window on that machine shows this core: a command that picks another
    /// session (`HC_SESSION=...`) talks to a core the window doesn't, so new spaces go by labels.
    var windowShowsCore: Bool { !command.contains("HC_SESSION=") }
}

func newServerId() -> String { "s" + String(UInt32.random(in: .min ... .max), radix: 16) }

/// Small, private storage: the servers and which one is active. The device key lives in the Keychain.
final class Settings {
    private let defaults = UserDefaults.standard

    var servers: [HostConfig] {
        get {
            guard let data = defaults.data(forKey: "servers") else { return [] }
            return (try? JSONDecoder().decode([HostConfig].self, from: data)) ?? []
        }
        set { defaults.set(try? JSONEncoder().encode(newValue), forKey: "servers") }
    }

    var activeServerId: String? {
        get { defaults.string(forKey: "activeServer") }
        set { defaults.set(newValue, forKey: "activeServer") }
    }

    /// The server in use: the chosen one, else the first.
    var active: HostConfig? {
        let all = servers
        return all.first { $0.id == activeServerId } ?? all.first
    }

    /// Adds or replaces [config] and makes it the active server.
    func save(_ config: HostConfig) {
        var all = servers
        if let i = all.firstIndex(where: { $0.id == config.id }) { all[i] = config } else { all.append(config) }
        servers = all
        activeServerId = config.id
    }

    func remove(_ id: String) {
        servers = servers.filter { $0.id != id }
        if activeServerId == id { activeServerId = servers.first?.id }
        defaults.removeObject(forKey: "lastTerminal:\(id)")
    }

    func lastTerminal(_ server: String) -> String? { defaults.string(forKey: "lastTerminal:\(server)") }
    func setLastTerminal(_ server: String, _ address: String?) { defaults.set(address, forKey: "lastTerminal:\(server)") }

    var fontSize: CGFloat {
        get { let v = defaults.double(forKey: "fontSize"); return v > 0 ? v : 13 }
        set { defaults.set(Double(newValue), forKey: "fontSize") }
    }
}
