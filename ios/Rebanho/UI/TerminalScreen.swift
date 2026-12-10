import SwiftTerm
import SwiftUI
import UIKit

/// One remote terminal, full screen: SwiftTerm's view fed by an attach stream.
struct TerminalScreen: View {
    @EnvironmentObject var store: HerdrStore
    let address: String

    var body: some View {
        let t = store.terminals.first { $0.address == address }
        TerminalHost(address: address, generation: store.connection?.generation ?? 0)
            .ignoresSafeArea(.container, edges: .bottom)
            .background(Color(hex: 0x0E1116))
            .navigationTitle(t?.displayName ?? address)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if let t {
                    ToolbarItem(placement: .principal) {
                        VStack(spacing: 1) {
                            Text(t.displayName).font(.headline).lineLimit(1)
                            HStack(spacing: 5) {
                                StatusDot(word: t.statusWord, size: 7)
                                Text(statusLabel(t)).font(.caption2).foregroundStyle(Palette.status(t.statusWord))
                            }
                        }
                    }
                }
            }
            .onAppear { store.rememberTerminal(address) }
    }
}

/// Wraps SwiftTerm's UIKit view; re-attaches when the connection comes back (new generation).
private struct TerminalHost: UIViewRepresentable {
    @EnvironmentObject var store: HerdrStore
    let address: String
    let generation: Int

    func makeCoordinator() -> TerminalController { TerminalController(address: address) }

    func makeUIView(context: Context) -> TerminalView {
        let c = context.coordinator
        let view = TerminalView(frame: .zero, font: UIFont.monospacedSystemFont(ofSize: store.settings.fontSize, weight: .regular))
        view.nativeBackgroundColor = UIColor(hex: 0x0E1116)
        view.nativeForegroundColor = UIColor(hex: 0xE6EDF3)
        view.caretColor = UIColor(hex: 0x7FD48B)
        view.keyboardAppearance = .dark
        view.terminalDelegate = c
        c.view = view
        c.settings = store.settings
        let pinch = UIPinchGestureRecognizer(target: c, action: #selector(TerminalController.pinched(_:)))
        view.addGestureRecognizer(pinch)
        return view
    }

    func updateUIView(_ view: TerminalView, context: Context) {
        context.coordinator.attach(api: store.connection?.api, generation: generation)
    }

    static func dismantleUIView(_ view: TerminalView, coordinator: TerminalController) {
        coordinator.detach()
    }
}

/// Moves bytes between the attach stream and the terminal view.
final class TerminalController: NSObject, TerminalViewDelegate, StreamSink {
    let address: String
    weak var view: TerminalView?
    var settings: Settings?
    private var stream: HcStream?
    private var attachedGeneration = -1
    private var size: (cols: Int, rows: Int)?
    private var attaching = false
    private var pendingApi: HcApi?

    init(address: String) { self.address = address }

    func attach(api: HcApi?, generation: Int) {
        guard let api, generation != attachedGeneration else { return }
        pendingApi = api
        attachedGeneration = generation
        tryAttach()
    }

    /// Attaches once the view knows its size, so the program draws for this screen from the start.
    private func tryAttach() {
        guard let api = pendingApi, let size, !attaching else { return }
        pendingApi = nil
        attaching = true
        stream?.close()
        stream = nil
        Task { @MainActor in
            defer { attaching = false }
            do {
                // Old screen out; the core replays the terminal's history.
                view?.feed(text: "\u{1b}[H\u{1b}[2J\u{1b}[3J")
                let display = Display(bg: "#0e1116", fg: "#e6edf3", cursor: "#7fd48b")
                stream = try await api.attach(address, cols: size.cols, rows: size.rows, display: display, sink: self)
                if let now = self.size, now != size { stream?.resize(cols: now.cols, rows: now.rows) }
                stream?.focus(true)
            } catch {
                view?.feed(text: "\r\n\u{1b}[31m\(L("core_terminal_open_failed")): \(error.localizedDescription)\u{1b}[0m\r\n")
            }
        }
    }

    func detach() {
        stream?.focus(false)
        stream?.close()
        stream = nil
    }

    @objc func pinched(_ g: UIPinchGestureRecognizer) {
        guard g.state == .changed, let view, let settings else { return }
        if g.scale > 1.12 || g.scale < 0.89 {
            let next = min(28, max(8, settings.fontSize + (g.scale > 1 ? 1 : -1)))
            settings.fontSize = next
            view.font = UIFont.monospacedSystemFont(ofSize: next, weight: .regular)
            g.scale = 1
        }
    }

    // MARK: StreamSink (connection queue)

    func onData(_ bytes: Data) {
        let slice = ArraySlice([UInt8](bytes))
        DispatchQueue.main.async { [weak self] in self?.view?.feed(byteArray: slice) }
    }

    func onClose(reason: [String: JSONValue]?) {
        DispatchQueue.main.async { [weak self] in
            guard let self, let view = self.view else { return }
            let msg: String
            if let reason {
                switch reason["reason"]?.string {
                case "killed": msg = L("core_terminal_killed")
                case "exited", "finished":
                    if let code = reason["exit_code"]?.int, code != 0 { msg = L("core_terminal_exited_code", code) } else { msg = L("core_terminal_exited") }
                default: msg = reason.isEmpty ? "" : L("core_terminal_exited")
                }
            } else {
                msg = L("core_terminal_line_dropped")
            }
            if !msg.isEmpty { view.feed(text: "\r\n\u{1b}[90m[\(msg)]\u{1b}[0m\r\n") }
        }
    }

    // MARK: TerminalViewDelegate

    func sizeChanged(source: TerminalView, newCols: Int, newRows: Int) {
        guard newCols > 0, newRows > 0 else { return }
        let first = size == nil
        size = (newCols, newRows)
        if first { tryAttach() } else { stream?.resize(cols: newCols, rows: newRows) }
    }

    func send(source: TerminalView, data: ArraySlice<UInt8>) {
        stream?.write(Data(data))
    }

    func setTerminalTitle(source: TerminalView, title: String) {}
    func hostCurrentDirectoryUpdate(source: TerminalView, directory: String?) {}
    func scrolled(source: TerminalView, position: Double) {}
    func rangeChanged(source: TerminalView, startY: Int, endY: Int) {}
    func iTermContent(source: TerminalView, content: ArraySlice<UInt8>) {}

    func requestOpenLink(source: TerminalView, link: String, params: [String: String]) {
        guard let url = URL(string: link), ["http", "https", "mailto"].contains(url.scheme?.lowercased() ?? "") else { return }
        UIApplication.shared.open(url)
    }

    func bell(source: TerminalView) {
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
    }

    func clipboardCopy(source: TerminalView, content: Data) {
        if let s = String(data: content, encoding: .utf8) { UIPasteboard.general.string = s }
    }

    func clipboardRead(source: TerminalView) -> Data? {
        UIPasteboard.general.string.map { Data($0.utf8) }
    }
}
