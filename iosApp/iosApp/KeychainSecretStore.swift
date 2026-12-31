import Foundation
import Security
import os
import Remote

/// The pairing in the Keychain: a generic password kept on this device only, readable after the first
/// unlock, never synchronised. Any failure reads as nil, or drops the write and keeps the old value;
/// only its status code is logged, never the value.
final class KeychainSecretStore: NSObject, SecretStore {
    private static let logger = Logger(subsystem: "app.backseat.remote", category: "keychain")

    private let item: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "app.backseat.remote",
        kSecAttrAccount as String: "pairing",
        kSecAttrSynchronizable as String: false,
    ]

    func read() -> String? {
        var query = item
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        guard status == errSecSuccess, let data = result as? Data else {
            if status != errSecItemNotFound { Self.failed("read", status) }
            return nil
        }
        return String(data: data, encoding: .utf8)
    }

    func write(value: String?) {
        guard let value else {
            let deleted = SecItemDelete(item as CFDictionary)
            if deleted != errSecSuccess && deleted != errSecItemNotFound { Self.failed("delete", deleted) }
            return
        }
        // Updated in place, so a write that fails leaves the old pairing rather than none.
        let changes: [String: Any] = [
            kSecValueData as String: Data(value.utf8),
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let updated = SecItemUpdate(item as CFDictionary, changes as CFDictionary)
        if updated == errSecSuccess { return }
        if updated != errSecItemNotFound {
            Self.failed("update", updated)
            return
        }
        let added = SecItemAdd(item.merging(changes) { _, new in new } as CFDictionary, nil)
        if added != errSecSuccess { Self.failed("add", added) }
    }

    private static func failed(_ action: String, _ status: OSStatus) {
        logger.error("keychain \(action, privacy: .public) failed: \(status, privacy: .public)")
    }
}
