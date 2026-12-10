import Foundation

/// A computer on the local network that takes SSH logins (macOS Remote Login announces itself).
struct FoundComputer: Identifiable, Equatable {
    var name: String
    var host: String
    var port: Int
    var id: String { name }
}

/// Looks for `_ssh._tcp` services with Bonjour while started, and resolves each to `name.local`.
@MainActor
final class SshDiscovery: NSObject, ObservableObject {
    @Published private(set) var found: [FoundComputer] = []
    private var browser: NetServiceBrowser?
    private var resolving: [NetService] = []

    func start() {
        guard browser == nil else { return }
        let b = NetServiceBrowser()
        b.delegate = self
        b.searchForServices(ofType: "_ssh._tcp.", inDomain: "local.")
        browser = b
    }

    func stop() {
        browser?.stop()
        browser = nil
        resolving.forEach { $0.stop() }
        resolving = []
    }

    fileprivate func resolved(_ s: NetService) {
        resolving.removeAll { $0 == s }
        guard var host = s.hostName, s.port > 0 else { return }
        if host.hasSuffix(".") { host.removeLast() }
        let c = FoundComputer(name: s.name, host: host, port: s.port)
        found = (found.filter { $0.name != c.name } + [c]).sorted { $0.name.lowercased() < $1.name.lowercased() }
    }

    fileprivate func lost(_ name: String) {
        found.removeAll { $0.name == name }
    }

    fileprivate func add(_ s: NetService) {
        resolving.append(s)
        s.delegate = self
        s.resolve(withTimeout: 5)
    }
}

extension SshDiscovery: NetServiceBrowserDelegate, NetServiceDelegate {
    nonisolated func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        MainActor.assumeIsolated { add(service) }
    }

    nonisolated func netServiceBrowser(_ browser: NetServiceBrowser, didRemove service: NetService, moreComing: Bool) {
        let name = service.name
        MainActor.assumeIsolated { lost(name) }
    }

    nonisolated func netServiceDidResolveAddress(_ sender: NetService) {
        MainActor.assumeIsolated { resolved(sender) }
    }

    nonisolated func netService(_ sender: NetService, didNotResolve errorDict: [String: NSNumber]) {
        MainActor.assumeIsolated { resolving.removeAll { $0 == sender } }
    }
}
