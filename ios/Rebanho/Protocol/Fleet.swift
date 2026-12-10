import Foundation

/// The live set of terminals, kept current by applying `events.subscribe` notifications.
final class FleetState {
    private(set) var seq: Int64 = -1
    private var order: [String] = []
    private var byAddress: [String: Terminal] = [:]

    var terminals: [Terminal] { order.compactMap { byAddress[$0] } }
    subscript(address: String) -> Terminal? { byAddress[address] }

    func reset(seq: Int64, terminals: [Terminal]) {
        self.seq = seq
        order = terminals.map(\.address)
        byAddress = Dictionary(terminals.map { ($0.address, $0) }, uniquingKeysWith: { _, b in b })
    }

    /// What changed, so the UI can notify.
    enum Change: Equatable {
        case none, snapshot, layout
        case statusChanged(Terminal, from: String?, to: String?)
        case updated(String)
    }

    private func put(_ t: Terminal) {
        if byAddress[t.address] == nil { order.append(t.address) }
        byAddress[t.address] = t
    }

    func apply(_ n: HcNotification) -> Change {
        let p = n.params
        let seq = p["seq"]?.int64
        switch n.method {
        case "heartbeat":
            return .none
        case "missed":
            let list = (try? p["terminals"]?.decode([Terminal].self)) ?? []
            reset(seq: seq ?? self.seq, terminals: list)
            return .snapshot
        case "event":
            if let seq {
                if seq <= self.seq { return .none }
                self.seq = seq
            }
            guard let type = p["type"]?.string else { return .none }
            if type == "doc" { return .layout }
            guard let address = p["terminal"]?.string else { return .none }
            return applyEvent(type, address, p["data"]?.object ?? [:])
        default:
            return .none
        }
    }

    private func applyEvent(_ type: String, _ address: String, _ data: [String: JSONValue]) -> Change {
        let current = byAddress[address]
        switch type {
        case "created", "restarted":
            guard let t = try? JSONValue.object(data).decode(Terminal.self) else { return .none }
            put(t)
            return .updated(address)
        case "removed":
            byAddress.removeValue(forKey: address)
            order.removeAll { $0 == address }
            return .updated(address)
        case "labels":
            if let record = try? data["record"]?.decode(Terminal.self) {
                put(record)
            } else if var c = current {
                c.labels = (data["labels"]?.object ?? [:]).mapValues { $0.string ?? "" }
                put(c)
            }
            return .updated(address)
        default:
            break
        }
        guard var next = current else { return .none }
        switch type {
        case "status":
            next.status = data["status"].flatMap { $0.isNull ? nil : try? $0.decode(Status.self) }
            next.reported = data["reported"]?.bool ?? current!.reported
            if data["status_ms"] != nil { next.statusMs = data["status_ms"]?.int64 ?? current!.statusMs }
            put(next)
            if current!.statusWord != next.statusWord {
                return .statusChanged(next, from: current!.statusWord, to: next.statusWord)
            }
            return .updated(address)
        case "title": next.title = data["title"]?.string ?? next.title
        case "size":
            next.cols = data["cols"]?.int ?? next.cols
            next.rows = data["rows"]?.int ?? next.rows
        case "turn": next.turn = data["turn"]?.int64 ?? next.turn
        case "keep": next.keep = data["keep"]?.bool ?? next.keep
        case "foreground": next.foreground = data.isEmpty ? nil : try? JSONValue.object(data).decode(Foreground.self)
        case "lost":
            next.reason = data["reason"]?.string
            next.exitCode = data["exit_code"]?.int
            next.foreground = nil
        case "finished":
            next.state = "finished"
            next.reason = data["reason"]?.string
            next.exitCode = data["exit_code"]?.int
            next.foreground = nil
        default:
            return .none
        }
        put(next)
        return .updated(address)
    }
}

/// What the dashboard shows: Herdr.app's spaces and tabs, with the terminals in each.
struct SpaceView: Identifiable, Equatable {
    var id: String
    var name: String
    var folder: String
    var tabs: [TabView]
    var terminals: [Terminal] { tabs.flatMap(\.terminals) }
    var attention: Int { terminals.filter(\.needsAttention).count }
}

struct TabView: Identifiable, Equatable {
    var id: String
    var name: String
    var terminals: [Terminal]
}

enum FleetLayout {
    static let otherId = "_other"

    /// Groups live terminals by Herdr.app's layout document when there is one, else by the
    /// `herdr.space` / `herdr.tab` labels. Terminals in no space end up in [otherName].
    static func group(_ terminals: [Terminal], doc: HerdrAppDoc?, otherName: String = "Other") -> [SpaceView] {
        let live = terminals.filter(\.isLive)
        let byAddress = Dictionary(live.map { ($0.address, $0) }, uniquingKeysWith: { a, _ in a })
        var placed = Set<String>()
        var spaces: [SpaceView] = []

        for space in doc?.spaces ?? [] {
            var tabs: [TabView] = []
            for (index, tab) in space.tabs.enumerated() {
                let inLayout = tab.terminals().compactMap { byAddress[$0] }
                let inLayoutIds = Set(inLayout.map(\.address))
                let labelled = live.filter { $0.tabId == tab.id && !inLayoutIds.contains($0.address) }
                let members = (inLayout + labelled).filter { placed.insert($0.address).inserted }
                if !members.isEmpty { tabs.append(TabView(id: tab.id, name: tabName(tab.name, members, index), terminals: members)) }
            }
            // Terminals labelled into this space but not in the document yet (a tab just made from the phone).
            let extra = live.filter { $0.spaceId == space.id && !placed.contains($0.address) }
            for (tabId, ts) in groupedInOrder(extra, by: { $0.tabId ?? "" }) {
                ts.forEach { placed.insert($0.address) }
                tabs.append(TabView(id: tabId, name: tabName("", ts, tabs.count), terminals: ts))
            }
            if !tabs.isEmpty {
                let name = space.name.trimmingCharacters(in: .whitespaces).isEmpty ? (space.folder as NSString).lastPathComponent : space.name
                spaces.append(SpaceView(id: space.id, name: name, folder: space.folder, tabs: tabs))
            }
        }

        // Labels without a document (or terminals newer than it).
        let rest = live.filter { !placed.contains($0.address) }
        for (spaceId, members) in groupedInOrder(rest.filter { $0.spaceId != nil }, by: { $0.spaceId! }) {
            let name = members.lazy.compactMap { $0.labels["where"] }.first.map { $0.components(separatedBy: " / ")[0] } ?? spaceId
            let tabs = groupedInOrder(members, by: { $0.tabId ?? "" }).enumerated().map { i, g in
                TabView(id: g.0, name: tabName("", g.1, i), terminals: g.1)
            }
            members.forEach { placed.insert($0.address) }
            spaces.append(SpaceView(id: spaceId, name: name, folder: "", tabs: tabs))
        }

        let orphans = live.filter { !placed.contains($0.address) }
        if !orphans.isEmpty {
            spaces.append(SpaceView(id: otherId, name: otherName, folder: "", tabs: [TabView(id: otherId, name: otherName, terminals: orphans)]))
        }
        return spaces
    }

    private static func tabName(_ name: String, _ members: [Terminal], _ index: Int) -> String {
        if !name.trimmingCharacters(in: .whitespaces).isEmpty { return name }
        for t in members {
            if let w = t.labels["where"], let r = w.range(of: " / ") {
                let after = String(w[r.upperBound...])
                if !after.trimmingCharacters(in: .whitespaces).isEmpty { return after }
            }
        }
        return "\(index + 1)"
    }

    /// Like `Dictionary(grouping:)`, but keeps the order keys first appear in.
    private static func groupedInOrder<K: Hashable>(_ items: [Terminal], by key: (Terminal) -> K) -> [(K, [Terminal])] {
        var keys: [K] = []
        var groups: [K: [Terminal]] = [:]
        for t in items {
            let k = key(t)
            if groups[k] == nil { keys.append(k) }
            groups[k, default: []].append(t)
        }
        return keys.map { ($0, groups[$0]!) }
    }
}

/// A command line as argv, with '…' and "…" quoting; nil for none (the shell).
func splitCommand(_ line: String) -> [String]? {
    var out: [String] = []
    var cur = ""
    var quote: Character?
    var any = false
    for c in line.trimmingCharacters(in: .whitespaces) {
        if let q = quote, c == q { quote = nil }
        else if quote != nil { cur.append(c) }
        else if c == "'" || c == "\"" { quote = c; any = true }
        else if c.isWhitespace {
            if !cur.isEmpty || any { out.append(cur) }
            cur = ""; any = false
        } else { cur.append(c) }
    }
    if !cur.isEmpty || any { out.append(cur) }
    return out.isEmpty ? nil : out
}
