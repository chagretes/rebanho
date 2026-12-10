import SwiftUI

/// The computer's terminals as Herdr's spaces and tabs; agents that need you stand out.
struct DashboardView: View {
    @EnvironmentObject var store: HerdrStore
    @Binding var path: [String]
    var onSettings: () -> Void
    var onAddServer: () -> Void
    @State private var creating: CreateTarget?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                header
                if store.link.isConnected && store.spaces.isEmpty {
                    empty
                } else {
                    let attention = store.terminals.filter(\.needsAttention)
                    if !attention.isEmpty {
                        section(L("look_role_blocked"))
                        ForEach(attention) { row($0, space: nil) }
                    }
                    HStack {
                        section(L("main_section_spaces"))
                        Spacer()
                        if store.link.isConnected {
                            Button { creating = .space } label: { Image(systemName: "plus") }
                                .accessibilityLabel(L("main_new_space"))
                        }
                    }
                    ForEach(store.spaces) { space in spaceCard(space) }
                }
            }
            .padding(16)
        }
        .background(Palette.bg)
        .refreshable { store.retryNow() }
        .sheet(item: $creating) { target in
            CreateSheet(target: target) { address in
                if let address { path.append(address) }
            }
            .environmentObject(store)
            .presentationDetents([.medium, .large])
        }
    }

    private var header: some View {
        HStack(alignment: .top) {
            VStack(alignment: .leading, spacing: 4) {
                Text("Rebanho").font(.largeTitle.bold())
                Menu {
                    Section(L("main_servers")) {
                        ForEach(store.servers) { s in
                            Button {
                                store.switchServer(s.id)
                            } label: {
                                if s.id == store.activeServer?.id { Label(s.label, systemImage: "checkmark") } else { Text(s.label) }
                            }
                        }
                    }
                    Button { onAddServer() } label: { Label(L("main_add_server"), systemImage: "plus") }
                } label: {
                    LinkLine(link: store.link, serverName: store.activeServer?.label)
                }
                .accessibilityLabel(L("main_switch_server"))
            }
            Spacer()
            Button(action: onSettings) { Image(systemName: "gearshape.fill").font(.title2) }
                .accessibilityLabel(L("main_cd_settings"))
                .foregroundStyle(Palette.muted)
        }
    }

    private var empty: some View {
        VStack(spacing: 16) {
            Text(L("main_no_terminals")).foregroundStyle(Palette.muted)
            Button { creating = .space } label: { Label(L("main_new_space"), systemImage: "plus") }
                .buttonStyle(.bordered)
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 120)
    }

    private func section(_ title: String) -> some View {
        Text(title.uppercased()).font(.caption.weight(.semibold)).foregroundStyle(Palette.muted).padding(.top, 6)
    }

    private func spaceCard(_ space: SpaceView) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(space.name).font(.headline)
                if space.attention > 0 {
                    Text("\(space.attention)").font(.caption2.bold()).padding(.horizontal, 7).padding(.vertical, 2)
                        .background(Palette.blocked, in: Capsule()).foregroundStyle(Palette.onAccent)
                }
                Spacer()
                if space.id != FleetLayout.otherId && store.link.isConnected {
                    Button { creating = .tab(space) } label: { Image(systemName: "plus") }
                        .accessibilityLabel(L("main_new_tab_in", space.name))
                }
            }
            ForEach(space.tabs) { tab in
                if space.tabs.count > 1 || tab.name != space.name {
                    Text(tab.name).font(.caption).foregroundStyle(Palette.muted).padding(.top, 2)
                }
                ForEach(tab.terminals) { row($0, space: space) }
            }
        }
        .padding(14)
        .background(Palette.surface, in: RoundedRectangle(cornerRadius: 16))
    }

    private func row(_ t: Terminal, space: SpaceView?) -> some View {
        Button { path.append(t.address) } label: {
            HStack(spacing: 10) {
                StatusDot(word: t.statusWord)
                VStack(alignment: .leading, spacing: 2) {
                    Text(t.displayName).foregroundStyle(Palette.text).lineLimit(1)
                    if let msg = t.status?.msg, !msg.isEmpty {
                        Text(msg).font(.caption).foregroundStyle(Palette.muted).lineLimit(1)
                    } else if space == nil, let w = t.labels["where"] {
                        Text(w).font(.caption).foregroundStyle(Palette.muted).lineLimit(1)
                    }
                }
                Spacer()
                if t.status != nil {
                    VStack(alignment: .trailing, spacing: 2) {
                        Text(statusLabel(t)).font(.caption).foregroundStyle(Palette.status(t.statusWord))
                        let when = ago(t.statusMs)
                        if !when.isEmpty { Text(when).font(.caption2).foregroundStyle(Palette.muted) }
                    }
                }
            }
            .padding(.vertical, 10).padding(.horizontal, 12)
            .background(t.needsAttention ? Palette.blocked.opacity(0.12) : Palette.surface2, in: RoundedRectangle(cornerRadius: 12))
        }
        .contextMenu {
            Button { path.append(t.address) } label: { Label(L("main_open"), systemImage: "terminal") }
            Button {
                Task { try? await store.connection?.api.interrupt(t.address) }
            } label: { Label(L("main_interrupt"), systemImage: "stop.circle") }
        }
    }
}

/// "Connected to mac ▾" under the title: the link's state in a few words.
struct LinkLine: View {
    let link: LinkState
    var serverName: String?

    var body: some View {
        HStack(spacing: 6) {
            Circle().fill(color).frame(width: 8, height: 8)
            Text(text).font(.subheadline).foregroundStyle(color).lineLimit(1)
            if serverName != nil { Image(systemName: "chevron.down").font(.caption2).foregroundStyle(Palette.muted) }
        }
    }

    private var text: String {
        switch link {
        case .notConfigured: return L("main_link_not_configured")
        case .idle: return L("main_link_idle")
        case .connecting(let a): return a > 1 ? L("main_link_connecting_attempt", a) : L("main_link_connecting")
        case .connected(let core): return L("main_link_connected", serverName ?? core)
        case .needsHostKey: return L("main_link_needs_key")
        case .hostKeyChanged: return L("main_link_key_changed")
        case .failed(let m, let s): return L("main_link_failed", m, s)
        }
    }

    private var color: Color {
        switch link {
        case .connected: return Palette.accent
        case .connecting, .idle: return Palette.muted
        case .needsHostKey: return Palette.blocked
        default: return Palette.error
        }
    }
}

enum CreateTarget: Identifiable {
    case space
    case tab(SpaceView)
    var id: String { if case .tab(let s) = self { return "tab:\(s.id)" }; return "space" }
}

/// New space (name, folder, what runs) or new tab in a space (name, what runs).
struct CreateSheet: View {
    @EnvironmentObject var store: HerdrStore
    @Environment(\.dismiss) private var dismiss
    let target: CreateTarget
    let onCreated: (String?) -> Void

    @State private var name = ""
    @State private var folder = ""
    @State private var preset = 0
    @State private var command = ""
    @State private var busy = false
    @State private var error: String?

    private let presets = ["", "claude", "codex"]

    var body: some View {
        NavigationStack {
            Form {
                TextField(L(isSpace ? "main_name_label" : "main_name_optional"), text: $name)
                if isSpace {
                    TextField(L("main_folder_label"), text: $folder)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                }
                Section(L("main_starts_with")) {
                    Picker(L("main_starts_with"), selection: $preset) {
                        Text(L("main_shell")).tag(0)
                        Text("claude").tag(1)
                        Text("codex").tag(2)
                        Text(L("main_other_command")).tag(3)
                    }
                    .pickerStyle(.segmented)
                    if preset == 3 {
                        TextField(L("main_command_label"), text: $command)
                            .textInputAutocapitalization(.never).autocorrectionDisabled().font(.system(.body, design: .monospaced))
                    }
                }
                if let error { Text(error).foregroundStyle(Palette.error).font(.footnote) }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(L("main_cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(busy ? L("main_creating") : L("main_create")) { create() }.disabled(busy)
                }
            }
        }
    }

    private var isSpace: Bool { if case .space = target { return true }; return false }
    private var title: String {
        if case .tab(let s) = target { return L("main_new_tab_in", s.name) }
        return L("main_new_space")
    }

    private func create() {
        busy = true; error = nil
        let cmd = preset == 3 ? command : presets[preset]
        Task {
            do {
                let address: String?
                switch target {
                case .space: address = try await store.newSpace(name: name, folder: folder, command: cmd)
                case .tab(let s): address = try await store.newTab(in: s, name: name, command: cmd)
                }
                dismiss()
                onCreated(address)
            } catch {
                self.error = L("main_create_failed", error.localizedDescription)
                busy = false
            }
        }
    }
}
