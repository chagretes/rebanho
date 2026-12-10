import Foundation

/// Frame kinds of herdr-core's framed mode: `[channel u32 LE][kind u8][len u32 LE][payload]`.
enum FrameKind: UInt8 {
    case data = 0, credit = 1, close = 2, resize = 3, focus = 4, facts = 5, automaticInput = 6, sizeControl = 7
}

struct Frame {
    var channel: UInt32
    var kind: UInt8
    var payload: Data
}

enum FrameCodec {
    static let header = 9
    static let maxPayload = 16 * 1024 * 1024

    static func encode(channel: UInt32, kind: FrameKind, payload: Data) -> Data {
        var out = Data(capacity: header + payload.count)
        out.append(u32(channel))
        out.append(kind.rawValue)
        out.append(u32(UInt32(payload.count)))
        out.append(payload)
        return out
    }

    static func u32(_ v: UInt32) -> Data { withUnsafeBytes(of: v.littleEndian) { Data($0) } }

    static func size(cols: Int, rows: Int) -> Data {
        var d = Data()
        d.append(contentsOf: withUnsafeBytes(of: UInt16(clamping: cols).littleEndian) { Array($0) })
        d.append(contentsOf: withUnsafeBytes(of: UInt16(clamping: rows).littleEndian) { Array($0) })
        return d
    }

    static func readU32(_ d: Data, at i: Int) -> UInt32 {
        let b = d.startIndex + i
        return UInt32(d[b]) | UInt32(d[b + 1]) << 8 | UInt32(d[b + 2]) << 16 | UInt32(d[b + 3]) << 24
    }

    static func readSize(_ d: Data) -> (cols: Int, rows: Int) {
        let b = d.startIndex
        return (Int(UInt16(d[b]) | UInt16(d[b + 1]) << 8), Int(UInt16(d[b + 2]) | UInt16(d[b + 3]) << 8))
    }

    /// Takes whole frames off the front of [buffer]; leaves a partial one there.
    static func drain(_ buffer: inout Data) throws -> [Frame] {
        var frames: [Frame] = []
        var off = 0
        while buffer.count - off >= header {
            let len = Int(readU32(buffer, at: off + 5))
            guard len <= maxPayload else { throw HcError(code: -1, message: "bad frame length \(len)") }
            guard buffer.count - off >= header + len else { break }
            let s = buffer.startIndex + off
            frames.append(Frame(
                channel: readU32(buffer, at: off),
                kind: buffer[s + 4],
                payload: Data(buffer[(s + header)..<(s + header + len)])
            ))
            off += header + len
        }
        if off > 0 { buffer = Data(buffer.dropFirst(off)) }
        return frames
    }
}

/// Receives one attach stream's frames, on the connection's queue.
protocol StreamSink: AnyObject {
    func onData(_ bytes: Data)
    func onControl(kind: UInt8, payload: Data)
    /// The stream is over: `reason` is the core's JSON (exited, killed, ...) or nil when the line dropped.
    func onClose(reason: [String: JSONValue]?)
}

extension StreamSink {
    func onControl(kind: UInt8, payload: Data) {}
}

/// One connection to herdr-core over any byte pipe (here, `hc connect` on an SSH exec channel).
/// Starts in plain mode (JSON-RPC, one message per line); `connect(framed: true)` switches to framed
/// mode for attach streams. Bytes come in through `feed`, go out through `write`.
final class HcConnection: @unchecked Sendable {
    let name: String
    private let write: (Data) -> Void
    private let lock = NSLock()
    private var nextId: Int64 = 1
    private var pending: [Int64: CheckedContinuation<JSONValue, Error>] = [:]
    private var sinks: [UInt32: StreamSink] = [:]
    private var early: [UInt32: [Frame]] = [:]
    private var buffer = Data()
    private var framedOut = false
    private var framedIn = false
    private var helloId: Int64 = -1
    private var helloWantsFramed = false
    private var closed = false
    private var closeWaiters: [CheckedContinuation<Void, Never>] = []
    private var notificationContinuation: AsyncStream<HcNotification>.Continuation?

    /// Notifications (events, heartbeats); finishes when the connection does.
    let notifications: AsyncStream<HcNotification>
    private(set) var hello: HelloResult?
    var isFramed: Bool { lock.withLock { framedOut } }
    var isClosed: Bool { lock.withLock { closed } }

    init(name: String, write: @escaping (Data) -> Void) {
        self.name = name
        self.write = write
        var cont: AsyncStream<HcNotification>.Continuation?
        notifications = AsyncStream(bufferingPolicy: .bufferingNewest(4096)) { cont = $0 }
        notificationContinuation = cont
    }

    /// Says hello. Must be the first call.
    func connect(framed: Bool) async throws -> HelloResult {
        let id = lock.withLock { () -> Int64 in
            let id = nextId; nextId += 1
            helloId = id; helloWantsFramed = framed
            return id
        }
        var params: [String: JSONValue] = ["generation": .number(1)]
        if framed { params["framed"] = .bool(true) }
        let result = try await call(id: id, method: "hello", params: params)
        let parsed = try result.decode(HelloResult.self)
        if framed {
            guard parsed.framed else { throw HcError(code: -1, message: "core refused framed mode") }
            lock.withLock { framedOut = true }
        }
        hello = parsed
        return parsed
    }

    func call(_ method: String, _ params: [String: JSONValue] = [:]) async throws -> JSONValue {
        let id = lock.withLock { () -> Int64 in let id = nextId; nextId += 1; return id }
        return try await call(id: id, method: method, params: params)
    }

    private func call(id: Int64, method: String, params: [String: JSONValue]) async throws -> JSONValue {
        let msg: JSONValue = .object([
            "jsonrpc": .string("2.0"), "id": .number(Double(id)), "method": .string(method), "params": .object(params),
        ])
        return try await withCheckedThrowingContinuation { cont in
            let refused = lock.withLock { () -> Bool in
                if closed { return true }
                pending[id] = cont
                return false
            }
            if refused { cont.resume(throwing: HcError(code: -1, message: "\(name): connection closed")); return }
            sendJSON(msg)
        }
    }

    private func sendJSON(_ msg: JSONValue) {
        guard let bytes = try? JSONEncoder().encode(msg) else { return }
        let framed = lock.withLock { framedOut }
        if framed {
            write(FrameCodec.encode(channel: 0, kind: .data, payload: bytes))
        } else {
            write(bytes + Data([0x0A]))
        }
    }

    /// Sends one frame on a stream channel (framed mode only).
    func sendFrame(channel: UInt32, kind: FrameKind, payload: Data) {
        guard lock.withLock({ framedOut && !closed }) else { return }
        write(FrameCodec.encode(channel: channel, kind: kind, payload: payload))
    }

    /// Routes a stream's frames to [sink], including any that arrived before it was registered.
    func register(channel: UInt32, sink: StreamSink) {
        let buffered = lock.withLock { () -> [Frame] in
            sinks[channel] = sink
            return early.removeValue(forKey: channel) ?? []
        }
        buffered.forEach { dispatch($0, to: sink) }
    }

    func unregister(channel: UInt32) {
        lock.withLock { _ = sinks.removeValue(forKey: channel) }
    }

    // MARK: reading

    /// Bytes from the pipe, in order.
    func feed(_ bytes: Data) {
        lock.withLock { buffer.append(bytes) }
        do {
            while true {
                let framed = lock.withLock { framedIn }
                if framed {
                    let frames = try lock.withLock { try FrameCodec.drain(&buffer) }
                    if frames.isEmpty { return }
                    frames.forEach(onFrame)
                } else {
                    // A line; reading stops after the hello reply when framing starts.
                    let line = lock.withLock { () -> Data? in
                        guard let nl = buffer.firstIndex(of: 0x0A) else { return nil }
                        let l = Data(buffer[buffer.startIndex..<nl])
                        buffer = Data(buffer[(nl + 1)...])
                        return l
                    }
                    guard let line else { return }
                    if !line.isEmpty { onJSON(line) }
                }
            }
        } catch {
            finish(error)
        }
    }

    private func onFrame(_ frame: Frame) {
        if frame.channel == 0 {
            if frame.kind == FrameKind.data.rawValue { onJSON(frame.payload) }
            return
        }
        let sink = lock.withLock { () -> StreamSink? in
            if let s = sinks[frame.channel] { return s }
            early[frame.channel, default: []].append(frame)
            return nil
        }
        if let sink { dispatch(frame, to: sink) }
    }

    private func dispatch(_ frame: Frame, to sink: StreamSink) {
        switch frame.kind {
        case FrameKind.data.rawValue:
            sink.onData(frame.payload)
        case FrameKind.close.rawValue:
            lock.withLock { _ = sinks.removeValue(forKey: frame.channel) }
            let reason = frame.payload.isEmpty ? [:] : (try? JSONDecoder().decode(JSONValue.self, from: frame.payload))?.object
            sink.onClose(reason: reason)
        default:
            sink.onControl(kind: frame.kind, payload: frame.payload)
        }
    }

    private func onJSON(_ data: Data) {
        guard let msg = (try? JSONDecoder().decode(JSONValue.self, from: data))?.object else { return }
        let id = msg["id"]?.int64
        let method = msg["method"]?.string
        if let id, method == nil {
            let cont = lock.withLock { () -> CheckedContinuation<JSONValue, Error>? in
                // Everything after the hello reply is framed.
                if id == helloId && helloWantsFramed && msg["result"] != nil { framedIn = true }
                return pending.removeValue(forKey: id)
            }
            guard let cont else { return }
            if let error = msg["error"], !error.isNull {
                cont.resume(throwing: HcError(
                    code: error["code"]?.int ?? -1,
                    message: error["message"]?.string ?? "error",
                    kind: error["data"]?["kind"]?.string,
                    hint: error["data"]?["hint"]?.string
                ))
            } else {
                cont.resume(returning: msg["result"] ?? .null)
            }
        } else if let method, id == nil {
            notificationContinuation?.yield(HcNotification(method: method, params: msg["params"]?.object ?? [:]))
        } else if let id, method != nil {
            // The core calling us (only cores dialing cores do this). Refuse politely.
            sendJSON(.object([
                "jsonrpc": .string("2.0"), "id": .number(Double(id)),
                "error": .object(["code": .number(-32601), "message": .string("method not found")]),
            ]))
        }
    }

    /// The pipe ended (or failed): every waiting call and stream learns it.
    func finish(_ error: Error?) {
        let (calls, streams, waiters) = lock.withLock { () -> ([CheckedContinuation<JSONValue, Error>], [StreamSink], [CheckedContinuation<Void, Never>]) in
            if closed { return ([], [], []) }
            closed = true
            let r = (Array(pending.values), Array(sinks.values), closeWaiters)
            pending.removeAll(); sinks.removeAll(); closeWaiters.removeAll()
            return r
        }
        let err = error ?? HcError(code: -1, message: "\(name): connection closed")
        calls.forEach { $0.resume(throwing: err) }
        streams.forEach { $0.onClose(reason: nil) }
        notificationContinuation?.finish()
        waiters.forEach { $0.resume() }
    }

    /// Returns when the connection is over.
    func waitClosed() async {
        await withCheckedContinuation { (c: CheckedContinuation<Void, Never>) in
            let done = lock.withLock { () -> Bool in
                if closed { return true }
                closeWaiters.append(c)
                return false
            }
            if done { c.resume() }
        }
    }
}
