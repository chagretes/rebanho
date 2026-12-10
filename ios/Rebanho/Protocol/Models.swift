import Foundation

/// Any JSON value, for the parts of herdr-core's messages the app reads loosely.
enum JSONValue: Codable, Equatable, Sendable {
    case null
    case bool(Bool)
    case number(Double)
    case string(String)
    case array([JSONValue])
    case object([String: JSONValue])

    init(from decoder: Decoder) throws {
        let c = try decoder.singleValueContainer()
        if c.decodeNil() { self = .null }
        else if let b = try? c.decode(Bool.self) { self = .bool(b) }
        else if let n = try? c.decode(Double.self) { self = .number(n) }
        else if let s = try? c.decode(String.self) { self = .string(s) }
        else if let a = try? c.decode([JSONValue].self) { self = .array(a) }
        else { self = .object(try c.decode([String: JSONValue].self)) }
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.singleValueContainer()
        switch self {
        case .null: try c.encodeNil()
        case .bool(let b): try c.encode(b)
        case .number(let n):
            // Whole numbers go out as integers: the core wants `"id":3`, not `3.0`.
            if n.rounded() == n, abs(n) < 1e15 { try c.encode(Int64(n)) } else { try c.encode(n) }
        case .string(let s): try c.encode(s)
        case .array(let a): try c.encode(a)
        case .object(let o): try c.encode(o)
        }
    }

    subscript(key: String) -> JSONValue? {
        if case .object(let o) = self { return o[key] }
        return nil
    }

    var string: String? { if case .string(let s) = self { return s }; return nil }
    var int: Int? { if case .number(let n) = self { return Int(n) }; return nil }
    var int64: Int64? { if case .number(let n) = self { return Int64(n) }; return nil }
    var bool: Bool? {
        switch self {
        case .bool(let b): return b
        case .string(let s): return s == "true" ? true : s == "false" ? false : nil
        default: return nil
        }
    }
    var object: [String: JSONValue]? { if case .object(let o) = self { return o }; return nil }
    var isNull: Bool { self == .null }

    /// Decodes a typed record from this value.
    func decode<T: Decodable>(_ type: T.Type) throws -> T {
        try JSONDecoder().decode(T.self, from: JSONEncoder().encode(self))
    }

    static func from<T: Encodable>(_ value: T) throws -> JSONValue {
        try JSONDecoder().decode(JSONValue.self, from: JSONEncoder().encode(value))
    }
}

/// One status record: the program's own words (idle, working, done, blocked, error).
struct Status: Codable, Equatable, Sendable {
    var state: String
    var app: String?
    var kind: String?
    var msg: String?
    var progress: Int?
    var title: String?
}

struct Foreground: Codable, Equatable, Sendable {
    var name: String = ""
    var argv: [String] = []
    var cwd: String = ""
    var pid: Int64?

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        name = (try? c.decode(String.self, forKey: .name)) ?? ""
        argv = (try? c.decode([String].self, forKey: .argv)) ?? []
        cwd = (try? c.decode(String.self, forKey: .cwd)) ?? ""
        pid = try? c.decode(Int64.self, forKey: .pid)
    }
}

/// A herdr-core terminal record (the subset the app uses; unknown fields are ignored).
struct Terminal: Codable, Equatable, Identifiable, Sendable {
    var address: String
    var argv: [String] = []
    var cols: Int = 0
    var rows: Int = 0
    var createdMs: Int64 = 0
    var cwd: String = ""
    var name: String?
    var title: String = ""
    var state: String = "live"
    var status: Status?
    var statusMs: Int64?
    var reported: Bool = false
    var labels: [String: String] = [:]
    var foreground: Foreground?
    var turn: Int64 = 0
    var reason: String?
    var exitCode: Int?
    var keep: Bool = false

    var id: String { address }

    enum CodingKeys: String, CodingKey {
        case address, argv, cols, rows, cwd, name, title, state, status, reported, labels, foreground, turn, reason, keep
        case createdMs = "created_ms", statusMs = "status_ms", exitCode = "exit_code"
    }

    init(address: String) { self.address = address }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        address = try c.decode(String.self, forKey: .address)
        argv = (try? c.decode([String].self, forKey: .argv)) ?? []
        cols = (try? c.decode(Int.self, forKey: .cols)) ?? 0
        rows = (try? c.decode(Int.self, forKey: .rows)) ?? 0
        createdMs = (try? c.decode(Int64.self, forKey: .createdMs)) ?? 0
        cwd = (try? c.decode(String.self, forKey: .cwd)) ?? ""
        name = try? c.decode(String.self, forKey: .name)
        title = (try? c.decode(String.self, forKey: .title)) ?? ""
        state = (try? c.decode(String.self, forKey: .state)) ?? "live"
        status = try? c.decode(Status.self, forKey: .status)
        statusMs = try? c.decode(Int64.self, forKey: .statusMs)
        reported = (try? c.decode(Bool.self, forKey: .reported)) ?? false
        labels = (try? c.decode([String: String].self, forKey: .labels)) ?? [:]
        foreground = try? c.decode(Foreground.self, forKey: .foreground)
        turn = (try? c.decode(Int64.self, forKey: .turn)) ?? 0
        reason = try? c.decode(String.self, forKey: .reason)
        exitCode = try? c.decode(Int.self, forKey: .exitCode)
        keep = (try? c.decode(Bool.self, forKey: .keep)) ?? false
    }

    var isLive: Bool { state == "live" }
    var statusWord: String? { status?.state }
    var spaceId: String? { labels["herdr.space"] }
    var tabId: String? { labels["herdr.tab"] }
    var needsAttention: Bool { isLive && (statusWord == "blocked" || statusWord == "error") }
    var isWorking: Bool { isLive && statusWord == "working" }

    /// What a person would call it: name, else title, else the foreground program.
    var displayName: String {
        if let n = name, !n.trimmingCharacters(in: .whitespaces).isEmpty { return n }
        if let t = status?.title, !t.trimmingCharacters(in: .whitespaces).isEmpty { return t }
        if !title.trimmingCharacters(in: .whitespaces).isEmpty, title.range(of: #"^[^@\s]+@[^:\s]+:.*$"#, options: .regularExpression) == nil { return title }
        if let s = shellName() { return s }
        return argv.first ?? address
    }

    /// A shell's own `user@host:path` title says nothing: show the program and the folder.
    private func shellName() -> String? {
        let fgName = foreground?.name ?? ""
        let program = !fgName.isEmpty ? fgName : argv.first.map { ($0 as NSString).lastPathComponent }
        var dir = foreground?.cwd ?? cwd
        while dir.hasSuffix("/") { dir.removeLast() }
        let folder = dir.split(separator: "/").last.map(String.init)
        let parts = [program, folder].compactMap { $0 }.filter { !$0.isEmpty }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}

struct CoreInfo: Codable, Sendable {
    var id: String = ""
    var name: String = ""
}

struct HelloResult: Codable, Sendable {
    var core: CoreInfo = CoreInfo()
    var features: [String] = []
    var framed: Bool = false

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        core = (try? c.decode(CoreInfo.self, forKey: .core)) ?? CoreInfo()
        features = (try? c.decode([String].self, forKey: .features)) ?? []
        framed = (try? c.decode(Bool.self, forKey: .framed)) ?? false
    }
}

struct SubscribeResult: Decodable {
    var seq: Int64
    var terminals: [Terminal]

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        seq = try c.decode(Int64.self, forKey: .seq)
        terminals = (try? c.decode([Terminal].self, forKey: .terminals)) ?? []
    }
    enum CodingKeys: String, CodingKey { case seq, terminals }
}

struct AttachResult: Decodable {
    var channel: UInt32
    var terminal: Terminal
    var automaticInput: Bool

    enum CodingKeys: String, CodingKey { case channel, terminal, automaticInput = "automatic_input" }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        channel = try c.decode(UInt32.self, forKey: .channel)
        terminal = try c.decode(Terminal.self, forKey: .terminal)
        automaticInput = (try? c.decode(Bool.self, forKey: .automaticInput)) ?? false
    }
}

/// Colors and cell size the terminal draws with, so programs can match them.
struct Display: Codable {
    var bg: String?
    var fg: String?
    var cursor: String?
}

/// A JSON-RPC notification (no id): `event`, `heartbeat`, `missed`.
struct HcNotification: Sendable {
    var method: String
    var params: [String: JSONValue]
}

/// Herdr.app's own layout, stored by the app in the core document `herdr-app`.
struct HerdrAppDoc: Decodable {
    var spaces: [Space] = []

    init(spaces: [Space]) { self.spaces = spaces }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        spaces = (try? c.decode([Space].self, forKey: .spaces)) ?? []
    }
    enum CodingKeys: String, CodingKey { case spaces }

    struct Space: Decodable {
        var id: String
        var name: String
        var folder: String
        var tabs: [Tab]

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            id = try c.decode(String.self, forKey: .id)
            name = (try? c.decode(String.self, forKey: .name)) ?? ""
            folder = (try? c.decode(String.self, forKey: .folder)) ?? ""
            tabs = (try? c.decode([Tab].self, forKey: .tabs)) ?? []
        }
        enum CodingKeys: String, CodingKey { case id, name, folder, tabs }
    }

    struct Tab: Decodable {
        var id: String
        var name: String
        var root: Node?

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            id = try c.decode(String.self, forKey: .id)
            name = (try? c.decode(String.self, forKey: .name)) ?? ""
            root = try? c.decode(Node.self, forKey: .root)
        }
        enum CodingKeys: String, CodingKey { case id, name, root }

        /// Terminal addresses in layout order.
        func terminals() -> [String] {
            var out: [String] = []
            root?.collect(into: &out)
            return out
        }
    }

    struct Node: Decodable {
        var children: [Node]
        var terminal: String?

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            children = (try? c.decode([Node].self, forKey: .children)) ?? []
            terminal = (try? c.decode(Content.self, forKey: .content))?.terminal
        }
        enum CodingKeys: String, CodingKey { case children, content }
        struct Content: Decodable { var terminal: String? }

        func collect(into out: inout [String]) {
            if let t = terminal { out.append(t) }
            children.forEach { $0.collect(into: &out) }
        }
    }
}

struct HcError: LocalizedError {
    var code: Int
    var message: String
    var kind: String?
    var hint: String?
    var errorDescription: String? { hint.map { "\(message) (\($0))" } ?? message }
}

struct ExecOutput {
    var code: Int?
    var stdout: String
    var stderr: String
    var ok: Bool { code == 0 }
}
