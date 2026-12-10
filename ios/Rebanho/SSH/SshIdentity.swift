import CryptoKit
import Foundation
import NIOSSH
import Security
import UIKit

/// This device's own SSH key: Ed25519, made on first use and kept in the Keychain (this device only,
/// out of backups).
final class SshIdentity: @unchecked Sendable {
    let privateKey: Curve25519.Signing.PrivateKey
    var nioKey: NIOSSHPrivateKey { NIOSSHPrivateKey(ed25519Key: privateKey) }

    private init(_ key: Curve25519.Signing.PrivateKey) { privateKey = key }

    /// The line to put in `~/.ssh/authorized_keys`.
    var authorizedKeysLine: String {
        let model = UIDevice.current.userInterfaceIdiom == .pad ? "iPad" : "iPhone"
        return String(openSSHPublicKey: nioKey.publicKey) + " rebanho@\(model)"
    }

    private static let service = "app.rebanho.ssh"
    private static let account = "device-key"

    static func loadOrCreate() -> SshIdentity {
        if let raw = read(), let key = try? Curve25519.Signing.PrivateKey(rawRepresentation: raw) {
            return SshIdentity(key)
        }
        let key = Curve25519.Signing.PrivateKey()
        save(key.rawRepresentation)
        return SshIdentity(key)
    }

    private static func read() -> Data? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
        ]
        var out: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &out) == errSecSuccess else { return nil }
        return out as? Data
    }

    private static func save(_ data: Data) {
        let base: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        SecItemDelete(base as CFDictionary)
        var add = base
        add[kSecValueData as String] = data
        // Readable after the first unlock (reconnecting in the background), never leaves the device.
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(add as CFDictionary, nil)
    }
}
