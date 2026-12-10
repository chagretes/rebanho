import SwiftUI

/// Adds or edits a server: turn on SSH, pick the computer, authorize this phone (password once,
/// or the key by hand), connect.
struct SetupView: View {
    @EnvironmentObject var store: HerdrStore
    /// nil on first run (nothing to go back to).
    var onDone: (() -> Void)?
    var startNew = false

    @StateObject private var discovery = SshDiscovery()
    @State private var editingId: String?
    @State private var name = ""
    @State private var host = ""
    @State private var port = "22"
    @State private var user = ""
    @State private var command = SshTarget.defaultCommand
    @State private var advanced = false
    @State private var password = ""
    @State private var byHand = false
    @State private var authorizing = false
    @State private var authError: String?
    @State private var askTrust: (HostConfig, HostKeySeen)?
    @State private var trustedNow: (String, HostKeySeen)?
    @State private var removing: HostConfig?
    @State private var copied = false
    /// After Connect: back to the dashboard once the new connection is up. 1 = asked, 2 = saw it start.
    @State private var leaving = 0

    private var current: HostConfig {
        store.servers.first { $0.id == editingId } ?? HostConfig(id: editingId ?? newServerId())
    }

    private var keyCommand: String {
        "mkdir -p ~/.ssh && echo '\(store.identity.authorizedKeysLine)' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys"
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text(L("main_setup_intro")).foregroundStyle(Palette.muted).font(.subheadline)
                serverChips
                step("1", L("main_step1_title")) {
                    Text(L("main_step1_body")).foregroundStyle(Palette.muted).font(.subheadline)
                }
                step("2", L("main_step3_title")) { addressFields }
                step("3", L("main_step_authorize_title")) { authorizeFields }

                if let fp = current.pinnedFingerprint {
                    Text(L("main_trusted_key", fp)).font(.caption.monospaced()).foregroundStyle(Palette.muted)
                }
                Button(action: connect) {
                    Text(L("main_connect")).font(.headline).frame(maxWidth: .infinity).frame(height: 44)
                }
                .buttonStyle(.borderedProminent)
                .disabled(host.trimmingCharacters(in: .whitespaces).isEmpty || user.trimmingCharacters(in: .whitespaces).isEmpty || authorizing)
                if authorizing { Text(L("main_authorizing")).font(.footnote).foregroundStyle(Palette.muted) }
                if let authError { Text(authError).font(.footnote).foregroundStyle(Palette.error) }

                if store.servers.contains(where: { $0.id == editingId }) {
                    Button(L("main_remove_server"), role: .destructive) { removing = current }
                }
                LinkLine(link: store.link, serverName: nil)
                Text(L("ios_background_note")).font(.caption).foregroundStyle(Palette.muted)
            }
            .padding(16)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(Palette.bg)
        .navigationTitle(L("main_setup_title"))
        .toolbar {
            if let onDone { ToolbarItem(placement: .cancellationAction) { Button(L("main_back"), action: onDone) } }
        }
        .onAppear {
            discovery.start()
            if editingId == nil { load(startNew ? nil : store.activeServer) }
        }
        .onDisappear { discovery.stop() }
        .onChange(of: store.link) { _, link in
            switch (leaving, link) {
            case (1, let l) where !l.isConnected: leaving = 2
            case (2, .connected): leaving = 0; onDone?()
            case (2, .failed), (2, .hostKeyChanged): leaving = 0
            default: break
            }
        }
        .alert(L("main_trust_title"), isPresented: Binding(get: { askTrust != nil }, set: { if !$0 { askTrust = nil } })) {
            Button(L("main_cancel"), role: .cancel) { askTrust = nil }
            Button(L("main_trust")) {
                if let (config, seen) = askTrust { askTrust = nil; authorize(config, trusted: seen) }
            }
        } message: {
            if let (_, seen) = askTrust { Text(L("main_trust_body") + "\n\n\(seen.type)\n\(seen.fingerprint)") }
        }
        .alert(L("main_trust_title"), isPresented: Binding(get: { if case .needsHostKey = store.link { return onDone != nil && askTrust == nil } else { return false } }, set: { _ in })) {
            Button(L("main_cancel"), role: .cancel) { leaving = 0 }
            Button(L("main_trust")) { if case .needsHostKey(let seen) = store.link { store.trustHostKey(seen) } }
        } message: {
            if case .needsHostKey(let seen) = store.link { Text(L("main_trust_body") + "\n\n\(seen.type)\n\(seen.fingerprint)") }
        }
        .confirmationDialog(L("main_remove_server"), isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), titleVisibility: .visible) {
            Button(L("main_remove"), role: .destructive) {
                if let r = removing { store.removeServer(r.id); removing = nil; load(store.activeServer) }
            }
        } message: {
            if let r = removing { Text(L("main_remove_server_confirm", r.label)) }
        }
    }

    // MARK: pieces

    private var serverChips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(store.servers) { s in
                    chip(s.label, on: s.id == editingId, dot: s.id == store.activeServer?.id ? store.link : nil) { load(s) }
                }
                chip("＋ " + L("main_new_server"), on: !store.servers.contains { $0.id == editingId }, dot: nil) { load(nil) }
            }
        }
    }

    private func chip(_ text: String, on: Bool, dot: LinkState?, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 6) {
                if let dot { Circle().fill(dot.isConnected ? Palette.accent : Palette.muted).frame(width: 7, height: 7) }
                Text(text).lineLimit(1)
            }
            .font(.subheadline)
            .padding(.horizontal, 12).padding(.vertical, 8)
            .foregroundStyle(on ? Palette.accent : Palette.text)
            .background(on ? Palette.accent.opacity(0.18) : Palette.surface2, in: Capsule())
        }
    }

    private var addressFields: some View {
        VStack(alignment: .leading, spacing: 10) {
            // Computers with Remote Login on announce themselves: one tap fills the address.
            Text(L(discovery.found.isEmpty ? "main_searching_network" : "main_found_on_network"))
                .font(.footnote).foregroundStyle(Palette.muted)
            if !discovery.found.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(discovery.found) { c in
                            chip(c.name, on: host == c.host && port == String(c.port), dot: nil) {
                                host = c.host; port = String(c.port)
                                if name.isEmpty { name = c.name }
                            }
                        }
                    }
                }
            }
            field(L("main_server_name_label"), $name)
            field(L("main_host_label"), $host).keyboardType(.URL)
            HStack {
                field(L("main_user_label"), $user)
                field(L("main_port_label"), $port).keyboardType(.numberPad).frame(width: 90)
            }
            Button(L(advanced ? "main_hide_advanced" : "main_advanced")) { advanced.toggle() }.font(.subheadline)
            if advanced {
                TextField(L("main_remote_command"), text: $command, axis: .vertical)
                    .font(.caption.monospaced()).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .padding(10).background(Palette.surface2, in: RoundedRectangle(cornerRadius: 10))
                Button(L("main_restore_default")) { command = SshTarget.defaultCommand }.font(.subheadline)
            }
        }
    }

    private var authorizeFields: some View {
        VStack(alignment: .leading, spacing: 10) {
            SecureField(L("main_password_label"), text: $password)
                .textContentType(.password)
                .padding(10).background(Palette.surface2, in: RoundedRectangle(cornerRadius: 10))
            Text(L("main_password_help")).font(.footnote).foregroundStyle(Palette.muted)
            Button(L(byHand ? "main_hide_by_hand" : "main_by_hand")) { byHand.toggle() }.font(.subheadline)
            if byHand {
                Text(L("main_by_hand_body")).font(.subheadline).foregroundStyle(Palette.muted)
                Text(keyCommand).font(.caption.monospaced()).textSelection(.enabled)
                    .padding(10).frame(maxWidth: .infinity, alignment: .leading)
                    .background(Palette.surface2, in: RoundedRectangle(cornerRadius: 10))
                HStack {
                    Button {
                        UIPasteboard.general.string = keyCommand
                        copied = true
                    } label: { Label(copied ? L("main_copied") : L("main_copy_command"), systemImage: "doc.on.doc") }
                        .buttonStyle(.bordered)
                    ShareLink(item: keyCommand) { Label(L("main_send_command"), systemImage: "square.and.arrow.up") }
                        .buttonStyle(.bordered)
                }
            }
        }
    }

    private func field(_ label: String, _ text: Binding<String>) -> some View {
        TextField(label, text: text)
            .textInputAutocapitalization(.never).autocorrectionDisabled()
            .padding(10).background(Palette.surface2, in: RoundedRectangle(cornerRadius: 10))
    }

    private func step<Content: View>(_ n: String, _ title: String, @ViewBuilder content: () -> Content) -> some View {
        Card {
            HStack(spacing: 10) {
                Text(n).font(.headline).foregroundStyle(Palette.onAccent)
                    .frame(width: 28, height: 28).background(Palette.accent, in: Circle())
                Text(title).font(.headline)
            }
            content()
        }
    }

    // MARK: actions

    private func load(_ s: HostConfig?) {
        let c = s ?? HostConfig()
        editingId = c.id
        name = c.name; host = c.host; port = String(c.port); user = c.user; command = c.command
        password = ""; authError = nil; trustedNow = nil
    }

    private func edited() -> HostConfig {
        var c = current
        c.name = name.trimmingCharacters(in: .whitespaces)
        c.host = host.trimmingCharacters(in: .whitespaces)
        c.port = Int(port) ?? 22
        c.user = user.trimmingCharacters(in: .whitespaces)
        c.command = command.trimmingCharacters(in: .whitespaces).isEmpty ? SshTarget.defaultCommand : command
        return c
    }

    private func connect() {
        leaving = 1
        if password.isEmpty { store.save(edited()) } else { authorize(edited(), trusted: nil) }
    }

    /// With a password: log in with it once, add the key, then connect with the key.
    private func authorize(_ config: HostConfig, trusted: HostKeySeen?) {
        authorizing = true; authError = nil
        let whereKey = "\(config.host):\(config.port)"
        if let trusted { trustedNow = (whereKey, trusted) }
        var withPin = config
        if let t = trusted ?? (trustedNow?.0 == whereKey ? trustedNow?.1 : nil) {
            withPin.pinnedHostKey = t.base64
        } else if current.host == config.host && current.port == config.port {
            withPin.pinnedHostKey = current.pinnedHostKey
        } else {
            withPin.pinnedHostKey = nil
        }
        let pw = password
        let identity = store.identity
        Task {
            defer { authorizing = false }
            do {
                let seen = try await store.authorizeWithPassword(withPin, password: pw, identity: identity)
                password = ""
                store.save(config, trusted: seen)
            } catch SshError.unknownHostKey(let seen) {
                leaving = 1
                askTrust = (config, seen)
            } catch SshError.hostKeyChanged {
                leaving = 0
                authError = L("main_link_key_changed")
            } catch SshError.authFailed {
                leaving = 0
                authError = L("main_password_refused")
            } catch {
                leaving = 0
                authError = L("main_authorize_failed", error.localizedDescription)
            }
        }
    }
}
