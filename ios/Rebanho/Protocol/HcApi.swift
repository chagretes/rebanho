import Foundation

/// Typed calls on top of `HcConnection`.
final class HcApi: @unchecked Sendable {
    let conn: HcConnection
    init(_ conn: HcConnection) { self.conn = conn }

    /// On a plain connection the connection then carries only notifications.
    func subscribe() async throws -> SubscribeResult {
        try await conn.call("events.subscribe").decode(SubscribeResult.self)
    }

    func keys(_ terminal: String, _ keys: [String]) async throws {
        _ = try await conn.call("terminal.keys", ["terminal": .string(terminal), "keys": .array(keys.map { .string($0) })])
    }

    /// Pastes text and presses Enter (after the person's draft or ~3 s of quiet).
    func send(_ terminal: String, text: String) async throws {
        _ = try await conn.call("terminal.send", ["terminal": .string(terminal), "text": .string(text)])
    }

    func interrupt(_ terminal: String) async throws {
        _ = try await conn.call("terminal.interrupt", ["terminal": .string(terminal)])
    }

    func kill(_ terminal: String) async throws {
        _ = try await conn.call("terminal.kill", ["terminal": .string(terminal)])
    }

    /// Writes a file beside the terminal (a pasted image) and returns where it landed. Types nothing.
    func put(_ terminal: String, name: String, bytes: Data) async throws -> String {
        let r = try await conn.call("terminal.put", [
            "terminal": .string(terminal), "name": .string(name), "data": .string(bytes.base64EncodedString()),
        ])
        return r["path"]?.string ?? name
    }

    /// Starts a terminal: [argv] as given, else [line] in the machine's shell, else just the shell.
    func run(argv: [String] = [], cwd: String? = nil, name: String? = nil, labels: [String: String] = [:], line: String? = nil) async throws -> Terminal {
        var p: [String: JSONValue] = [:]
        if !argv.isEmpty { p["argv"] = .array(argv.map { .string($0) }) }
        if let line { p["line"] = .string(line) }
        if let cwd { p["cwd"] = .string(cwd) }
        if let name { p["name"] = .string(name) }
        if !labels.isEmpty { p["labels"] = .object(labels.mapValues { .string($0) }) }
        let r = try await conn.call("terminal.run", p)
        return try (r["terminal"] ?? r).decode(Terminal.self)
    }

    /// Runs a program on the core's machine without a terminal; a nonzero exit is a result, not an error.
    func exec(_ argv: [String], timeoutSeconds: Int = 30) async throws -> ExecOutput {
        let r = try await conn.call("machine.exec", ["argv": .array(argv.map { .string($0) }), "timeout": .number(Double(timeoutSeconds))])
        func text(_ key: String) -> String {
            guard let b64 = r[key]?.string, let d = Data(base64Encoded: b64) else { return "" }
            return String(decoding: d, as: UTF8.self)
        }
        return ExecOutput(code: r["code"]?.int, stdout: text("stdout"), stderr: text("stderr"))
    }

    func herdrAppLayout() async throws -> HerdrAppDoc? {
        let r = try await conn.call("doc.get", ["name": .string("herdr-app")])
        guard let value = r["value"], !value.isNull else { return nil }
        return try? value.decode(HerdrAppDoc.self)
    }

    /// Opens a raw stream to a live terminal; needs a framed connection.
    func attach(_ terminal: String, cols: Int, rows: Int, history: Int = 1000, display: Display? = nil, sink: StreamSink) async throws -> HcStream {
        precondition(conn.isFramed, "attach needs a framed connection")
        var p: [String: JSONValue] = [
            "terminal": .string(terminal), "cols": .number(Double(cols)), "rows": .number(Double(rows)), "history": .number(Double(history)),
        ]
        if let display { p["display"] = try JSONValue.from(display) }
        let result = try await conn.call("terminal.attach", p).decode(AttachResult.self)
        let automatic = result.automaticInput && (conn.hello?.features.contains("automatic_input") ?? false)
        let stream = HcStream(conn: conn, channel: result.channel, terminal: result.terminal, automaticInput: automatic, sink: sink)
        conn.register(channel: result.channel, sink: stream)
        return stream
    }
}

/// A live attach stream: keys out, output in (to the sink given to `HcApi.attach`).
final class HcStream: StreamSink, @unchecked Sendable {
    private let conn: HcConnection
    let channel: UInt32
    let terminal: Terminal
    private let automaticInput: Bool
    private weak var sink: StreamSink?
    private(set) var isOpen = true

    init(conn: HcConnection, channel: UInt32, terminal: Terminal, automaticInput: Bool, sink: StreamSink) {
        self.conn = conn
        self.channel = channel
        self.terminal = terminal
        self.automaticInput = automaticInput
        self.sink = sink
    }

    func onData(_ bytes: Data) {
        sink?.onData(bytes)
        // Bytes go straight to the emulator's queue: count them as consumed.
        if isOpen { conn.sendFrame(channel: channel, kind: .credit, payload: FrameCodec.u32(UInt32(bytes.count))) }
    }

    func onControl(kind: UInt8, payload: Data) { sink?.onControl(kind: kind, payload: payload) }

    func onClose(reason: [String: JSONValue]?) {
        isOpen = false
        sink?.onClose(reason: reason)
    }

    func write(_ bytes: Data) {
        if isOpen && !bytes.isEmpty { conn.sendFrame(channel: channel, kind: .data, payload: bytes) }
    }

    /// Input the app types on the person's behalf (a pasted image path, say).
    func writeAutomatic(_ bytes: Data) {
        guard isOpen, !bytes.isEmpty else { return }
        conn.sendFrame(channel: channel, kind: automaticInput ? .automaticInput : .data, payload: bytes)
    }

    func resize(cols: Int, rows: Int) {
        if isOpen { conn.sendFrame(channel: channel, kind: .resize, payload: FrameCodec.size(cols: cols, rows: rows)) }
    }

    func focus(_ gained: Bool) {
        if isOpen { conn.sendFrame(channel: channel, kind: .focus, payload: Data([gained ? 1 : 0])) }
    }

    func close() {
        guard isOpen else { return }
        isOpen = false
        // The core answers with an empty CLOSE, which reaches the sink's onClose.
        conn.sendFrame(channel: channel, kind: .close, payload: Data())
    }
}
