import SwiftUI

@main
struct RebanhoApp: App {
    @StateObject private var store = HerdrStore()

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(store)
                .preferredColorScheme(.dark)
                .tint(Palette.accent)
        }
    }
}

/// Setup until a server is saved; then the dashboard, with terminals pushed on top.
struct RootView: View {
    @EnvironmentObject var store: HerdrStore
    @Environment(\.scenePhase) private var phase
    @State private var path: [String] = []
    @State private var setup: SetupMode?

    enum SetupMode: Identifiable {
        case edit, new
        var id: Int { self == .edit ? 0 : 1 }
    }

    var body: some View {
        Group {
            if store.servers.isEmpty {
                NavigationStack { SetupView(onDone: nil) }
            } else {
                NavigationStack(path: $path) {
                    DashboardView(path: $path, onSettings: { setup = .edit }, onAddServer: { setup = .new })
                        .navigationDestination(for: String.self) { TerminalScreen(address: $0) }
                }
            }
        }
        .fullScreenCover(item: $setup) { mode in
            NavigationStack { SetupView(onDone: { setup = nil }, startNew: mode == .new) }
                .environmentObject(store)
        }
        .alert(L("main_trust_title"), isPresented: needsKey) {
            Button(L("main_cancel"), role: .cancel) {}
            Button(L("main_trust")) { if case .needsHostKey(let seen) = store.link { store.trustHostKey(seen) } }
        } message: {
            if case .needsHostKey(let seen) = store.link {
                Text(L("main_trust_body") + "\n\n\(seen.type)\n\(seen.fingerprint)")
            }
        }
        .alert(L("main_key_changed_title"), isPresented: keyChanged) {
            Button(L("main_dont_connect"), role: .cancel) {}
            Button(L("main_accept_new_key"), role: .destructive) {
                if case .hostKeyChanged(let seen, _) = store.link { store.trustHostKey(seen) }
            }
        } message: {
            if case .hostKeyChanged(let seen, let before) = store.link {
                Text(L("main_key_changed_body") + "\n\n" + L("main_key_before", before ?? "?") + "\n" + L("main_key_now", seen.fingerprint))
            }
        }
        .onChange(of: phase) { _, p in
            // iOS suspends the app soon after it leaves the screen: let go, and come back fresh.
            switch p {
            case .active: store.start()
            case .background: store.stop()
            default: break
            }
        }
        .onChange(of: store.activeServer?.id) { _, _ in path = [] }
        .onAppear {
            store.start()
            #if DEBUG
            if let open = ProcessInfo.processInfo.environment["REBANHO_OPEN"] { path = [open] }
            if ProcessInfo.processInfo.environment["REBANHO_SETUP"] != nil { setup = .new }
            #endif
        }
    }

    /// Only outside setup: there the trust question is asked in place.
    private var needsKey: Binding<Bool> {
        Binding(get: { if case .needsHostKey = store.link { return setup == nil } else { return false } }, set: { _ in })
    }

    private var keyChanged: Binding<Bool> {
        Binding(get: { if case .hostKeyChanged = store.link { return true } else { return false } }, set: { _ in })
    }
}
