import Foundation
import Security

/// The id this iPhone gives its photo library when it shares photos with a Family (contracts/family-everyday.md,
/// Shared photos): each phone reads, compares and removes only the photos of its own library, so a person's two
/// iPhones never remove each other's. Kept in the Keychain for this device only: a reinstall keeps it, another device
/// (or a backup restored onto one) makes its own. It names a library, not a person, and is sent only with shared photos.
enum PhotoLibraryID {
    private static let service = "ai.impo.photo-library"
    private static let account = "id"

    /// The stored id, made once.
    static var current: String {
        if let stored = read() { return stored }
        let made = UUID().uuidString.lowercased()
        // A failed write (no Keychain on this run) still answers an id; the next run makes and stores another.
        _ = write(made)
        return read() ?? made
    }

    private static func read() -> String? {
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account,
                                    kSecReturnData as String: true, kSecMatchLimit as String: kSecMatchLimitOne]
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess, let data = item as? Data,
              let value = String(data: data, encoding: .utf8), UUID(uuidString: value) != nil else { return nil }
        return value.lowercased()
    }

    private static func write(_ value: String) -> Bool {
        let item: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account,
                                   kSecValueData as String: Data(value.utf8), kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        return SecItemAdd(item as CFDictionary, nil) == errSecSuccess
    }
}
