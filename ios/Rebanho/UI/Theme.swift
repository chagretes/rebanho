import SwiftUI

/// The Android app's "Rebanho Night" colors.
enum Palette {
    static let bg = Color(hex: 0x0E1116)
    static let surface = Color(hex: 0x161B22)
    static let surface2 = Color(hex: 0x1F2630)
    static let line = Color(hex: 0x30363D)
    static let text = Color(hex: 0xE6EDF3)
    static let muted = Color(hex: 0x8B949E)
    static let accent = Color(hex: 0x7FD48B)
    static let onAccent = Color(hex: 0x0E1116)
    static let blocked = Color(hex: 0xF0883E)
    static let error = Color(hex: 0xF85149)
    static let working = Color(hex: 0x58A6FF)
    static let done = Color(hex: 0x7FD48B)
    static let idle = Color(hex: 0x6E7681)

    static func status(_ word: String?) -> Color {
        switch word {
        case "blocked": return blocked
        case "error": return error
        case "working": return working
        case "done": return done
        case "idle", nil: return idle
        default: return muted
        }
    }
}

extension Color {
    init(hex: UInt32) {
        self.init(.sRGB, red: Double(hex >> 16 & 0xFF) / 255, green: Double(hex >> 8 & 0xFF) / 255, blue: Double(hex & 0xFF) / 255)
    }
}

extension UIColor {
    convenience init(hex: UInt32) {
        self.init(red: CGFloat(hex >> 16 & 0xFF) / 255, green: CGFloat(hex >> 8 & 0xFF) / 255, blue: CGFloat(hex & 0xFF) / 255, alpha: 1)
    }
}

/// What the status says, in the person's words (shared with the Android app).
func statusLabel(_ t: Terminal) -> String {
    switch t.statusWord {
    case "blocked":
        switch t.status?.kind {
        case "permission": return L("look_status_permission")
        case "question": return L("look_status_question")
        case "auth": return L("look_status_auth")
        default: return L("look_status_waiting")
        }
    case "error": return L("look_status_error")
    case "working":
        if let p = t.status?.progress { return L("look_status_working_progress", String(p)) }
        return L("look_status_working")
    case "done": return L("look_status_done")
    default: return L("look_status_idle")
    }
}

/// "3 min ago" from a status time.
func ago(_ ms: Int64?) -> String {
    guard let ms else { return "" }
    let s = max(0, Int(Date().timeIntervalSince1970) - Int(ms / 1000))
    if s < 60 { return L("look_ago_now") }
    if s < 3600 { return L("look_ago_minutes", s / 60) }
    if s < 86400 { return L("look_ago_hours", s / 3600) }
    return L("look_ago_days", s / 86400)
}

struct StatusDot: View {
    var word: String?
    var size: CGFloat = 10
    @State private var pulse = false

    var body: some View {
        Circle()
            .fill(Palette.status(word))
            .frame(width: size, height: size)
            .opacity(word == "working" && pulse ? 0.35 : 1)
            .animation(word == "working" ? .easeInOut(duration: 0.9).repeatForever(autoreverses: true) : .default, value: pulse)
            .onAppear { pulse = true }
    }
}

struct Card<Content: View>: View {
    @ViewBuilder var content: Content
    var body: some View {
        VStack(alignment: .leading, spacing: 10) { content }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Palette.surface, in: RoundedRectangle(cornerRadius: 16))
    }
}
