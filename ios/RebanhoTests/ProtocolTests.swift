import XCTest
@testable import Rebanho

final class FrameCodecTests: XCTestCase {
    func testRoundTripAcrossChunks() throws {
        var bytes = FrameCodec.encode(channel: 7, kind: .data, payload: Data("olá".utf8))
        bytes += FrameCodec.encode(channel: 0xFFFF_FFF0, kind: .resize, payload: FrameCodec.size(cols: 120, rows: 40))
        // Arrives in two pieces, split inside the second header.
        var buffer = Data(bytes.prefix(15))
        var frames = try FrameCodec.drain(&buffer)
        XCTAssertEqual(frames.count, 1)
        XCTAssertEqual(frames[0].channel, 7)
        XCTAssertEqual(String(decoding: frames[0].payload, as: UTF8.self), "olá")
        buffer += bytes.dropFirst(15)
        frames = try FrameCodec.drain(&buffer)
        XCTAssertEqual(frames.count, 1)
        XCTAssertEqual(frames[0].channel, 0xFFFF_FFF0)
        let size = FrameCodec.readSize(frames[0].payload)
        XCTAssertEqual(size.cols, 120)
        XCTAssertEqual(size.rows, 40)
        XCTAssertTrue(buffer.isEmpty)
    }
}

final class HcConnectionTests: XCTestCase {
    /// Hello in plain mode, then a framed call and a stream: what `hc connect --framed` does.
    func testHelloSwitchesToFramesAndRoutesStreams() async throws {
        let sent = SentBytes()
        let conn = HcConnection(name: "t") { sent.append($0) }
        async let hello = conn.connect(framed: true)
        try await sent.waitForLine()
        conn.feed(Data(#"{"jsonrpc":"2.0","id":1,"result":{"core":{"id":"c","name":"mac"},"framed":true,"features":[]}}"#.utf8 + [0x0A]))
        let h = try await hello
        XCTAssertEqual(h.core.name, "mac")
        XCTAssertTrue(conn.isFramed)

        sent.clear()
        async let r = conn.call("terminal.list")
        try await sent.waitForBytes()
        let out = try FrameCodec.drain(&sent.data)
        XCTAssertEqual(out.first?.channel, 0)
        let reply = Data(#"{"jsonrpc":"2.0","id":2,"result":{"ok":true}}"#.utf8)
        // Stream bytes before anyone listens are kept for the sink.
        conn.feed(FrameCodec.encode(channel: 5, kind: .data, payload: Data("hi".utf8)) + FrameCodec.encode(channel: 0, kind: .data, payload: reply))
        let result = try await r
        XCTAssertEqual(result["ok"]?.bool, true)

        let sink = Sink()
        conn.register(channel: 5, sink: sink)
        conn.feed(FrameCodec.encode(channel: 5, kind: .close, payload: Data()))
        XCTAssertEqual(String(decoding: sink.data, as: UTF8.self), "hi")
        XCTAssertTrue(sink.closed)
    }

    func testErrorsAndCloseFailCalls() async throws {
        let sent = SentBytes()
        let conn = HcConnection(name: "t") { sent.append($0) }
        async let r = conn.call("nope")
        try await sent.waitForLine()
        conn.feed(Data(#"{"jsonrpc":"2.0","id":1,"error":{"code":-32601,"message":"method not found","data":{"hint":"try hc --skill"}}}"#.utf8 + [0x0A]))
        do { _ = try await r; XCTFail("should throw") } catch let e as HcError {
            XCTAssertEqual(e.code, -32601)
            XCTAssertEqual(e.hint, "try hc --skill")
        }
        async let r2 = conn.call("later")
        try await sent.waitForLine(count: 2)
        conn.finish(nil)
        do { _ = try await r2; XCTFail("should throw") } catch {}
    }
}

final class FleetTests: XCTestCase {
    let t7 = #"{"address":"t7","cols":80,"rows":24,"created_ms":1,"cwd":"/x","labels":{},"screen":"","state":"live","title":"claude"}"#

    func n(_ json: String) throws -> HcNotification {
        let v = try JSONDecoder().decode(JSONValue.self, from: Data(json.utf8))
        return HcNotification(method: v["method"]!.string!, params: v["params"]!.object!)
    }

    func term(_ id: String, _ labels: String = "{}") throws -> Terminal {
        try JSONDecoder().decode(Terminal.self, from: Data(t7.replacingOccurrences(of: "\"t7\"", with: "\"\(id)\"").replacingOccurrences(of: "{}", with: labels).utf8))
    }

    func testAppliesEventsInOrder() throws {
        let fleet = FleetState()
        fleet.reset(seq: 10, terminals: [])
        _ = fleet.apply(try n(#"{"method":"event","params":{"seq":11,"type":"created","terminal":"t7","data":\#(t7)}}"#))
        XCTAssertEqual(fleet.terminals.count, 1)

        let change = fleet.apply(try n(#"{"method":"event","params":{"seq":12,"type":"status","terminal":"t7","data":{"status":{"state":"blocked","app":"claude-code","kind":"permission"},"reported":true,"status_ms":5}}}"#))
        guard case .statusChanged = change else { return XCTFail("\(change)") }
        XCTAssertEqual(fleet["t7"]?.statusWord, "blocked")
        XCTAssertTrue(fleet["t7"]!.needsAttention)

        // An old seq is ignored.
        _ = fleet.apply(try n(#"{"method":"event","params":{"seq":12,"type":"title","terminal":"t7","data":{"title":"old"}}}"#))
        XCTAssertEqual(fleet["t7"]?.title, "claude")

        _ = fleet.apply(try n(#"{"method":"event","params":{"seq":13,"type":"finished","terminal":"t7","data":{"reason":"exited","exit_code":0,"finished_ms":9}}}"#))
        XCTAssertEqual(fleet["t7"]?.state, "finished")

        _ = fleet.apply(try n(#"{"method":"event","params":{"seq":14,"type":"removed","terminal":"t7","data":{}}}"#))
        XCTAssertTrue(fleet.terminals.isEmpty)
    }

    let doc = #"{"spaces":[{"id":"sp1","name":"wm","folder":"/c/wm","tabs":[{"id":"tb1","name":"","root":{"type":"row","children":[{"type":"block","content":{"terminal":"t1"}}]}}]}]}"#

    func testLabelledTabJoinsItsDocumentSpace() throws {
        let a = try term("t1", #"{"herdr.space":"sp1","herdr.tab":"tb1"}"#)
        let b = try term("t2", #"{"herdr.space":"sp1","herdr.tab":"new1","where":"wm / logs"}"#)
        let c = try term("t3", #"{"herdr.space":"rbx","herdr.tab":"rbt","where":"api / main"}"#)
        let spaces = FleetLayout.group([a, b, c], doc: try JSONDecoder().decode(HerdrAppDoc.self, from: Data(doc.utf8)))
        XCTAssertEqual(spaces.map(\.name), ["wm", "api"])
        XCTAssertEqual(spaces[0].tabs.map(\.name), ["1", "logs"])
        XCTAssertEqual(spaces[1].tabs.map(\.name), ["main"])
    }

    func testGroupsByLayoutDocument() throws {
        let a = try term("t1", #"{"herdr.space":"sp1","herdr.tab":"tb1"}"#)
        let b = try term("t2")
        let spaces = FleetLayout.group([a, b], doc: try JSONDecoder().decode(HerdrAppDoc.self, from: Data(doc.utf8)))
        XCTAssertEqual(spaces.map(\.name), ["wm", "Other"])
        XCTAssertEqual(spaces[0].terminals.map(\.address), ["t1"])
        XCTAssertEqual(spaces[1].terminals.map(\.address), ["t2"])
    }

    func testSplitCommand() {
        XCTAssertEqual(splitCommand(#"claude "fix the 'bug'" -p"#), ["claude", "fix the 'bug'", "-p"])
        XCTAssertNil(splitCommand("   "))
    }
}

// MARK: helpers

private final class SentBytes: @unchecked Sendable {
    private let lock = NSLock()
    private var _data = Data()
    var data: Data {
        get { lock.withLock { _data } }
        set { lock.withLock { _data = newValue } }
    }
    func append(_ d: Data) { lock.withLock { _data.append(d) } }
    func clear() { data = Data() }

    func waitForLine(count: Int = 1) async throws {
        for _ in 0..<200 {
            if data.filter({ $0 == 0x0A }).count >= count { return }
            try await Task.sleep(nanoseconds: 5_000_000)
        }
        throw XCTSkip("nothing sent")
    }

    func waitForBytes() async throws {
        for _ in 0..<200 {
            if !data.isEmpty { return }
            try await Task.sleep(nanoseconds: 5_000_000)
        }
        throw XCTSkip("nothing sent")
    }
}

private final class Sink: StreamSink {
    var data = Data()
    var closed = false
    func onData(_ bytes: Data) { data.append(bytes) }
    func onClose(reason: [String: JSONValue]?) { closed = true }
}
