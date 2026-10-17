import Foundation
import Security

/// The watch's own credential for the API (contracts/echo-sessions.md, Device credentials), handed over by the
/// iPhone once and kept in this watch's keychain. `owner` is the account it stands for; `api` the server it speaks to.
struct WatchCredential: Codable, Equatable, Sendable {
    let token: String
    let owner: String
    let api: URL
    init?(message: [String: Any]) {
        guard let token = message["watchCredential"] as? String, token.hasPrefix("impo-device-"),
              let owner = message["echoOwner"] as? String, !owner.isEmpty,
              let api = (message["watchAPI"] as? String).flatMap(URL.init(string:)) else { return nil }
        self.token = token; self.owner = owner; self.api = api
    }
}

enum WatchCredentialStore {
    private static var query: [String: Any] { [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: "ai.impo.watch", kSecAttrAccount as String: "device-credential"] }
    static func load() -> WatchCredential? {
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query.merging([kSecReturnData as String: true, kSecMatchLimit as String: kSecMatchLimitOne]) { $1 } as CFDictionary, &item)
        guard status == errSecSuccess, let data = item as? Data else { return nil }
        return try? JSONDecoder().decode(WatchCredential.self, from: data)
    }
    static func save(_ credential: WatchCredential) throws {
        let data = try JSONEncoder().encode(credential)
        SecItemDelete(query as CFDictionary)
        let status = SecItemAdd(query.merging([kSecValueData as String: data, kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]) { $1 } as CFDictionary, nil)
        guard status == errSecSuccess else { throw NSError(domain: NSOSStatusErrorDomain, code: Int(status)) }
    }
    static func clear() { SecItemDelete(query as CFDictionary) }
}
