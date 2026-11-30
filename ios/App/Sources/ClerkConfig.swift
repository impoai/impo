import Foundation
#if targetEnvironment(macCatalyst)
import Security
#endif

/// Configuration is supplied by the app's local xcconfig, never by checked-in credentials.
enum ClerkConfig {
    static let publishableKey: String = {
        #if DEBUG
        value("ImpoClerkKeyDebug")
        #else
        value("ImpoClerkKeyRelease")
        #endif
    }()
    static var isConfigured: Bool { !publishableKey.isEmpty }
    static let apiBaseURL = value("ImpoAPIBaseURL").isEmpty ? "https://api.example.invalid" : value("ImpoAPIBaseURL")
    #if targetEnvironment(macCatalyst)
    static func checkKeychain() -> Bool {
        let value = Data([1])
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "ai.impo.desktop.catalyst.release-check",
            kSecAttrAccount as String: UUID().uuidString,
        ]
        var item = query
        item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        item[kSecValueData as String] = value
        let add = SecItemAdd(item as CFDictionary, nil)
        guard add == errSecSuccess else {
            print("Catalyst keychain add OSStatus \(add)")
            return false
        }
        var read = query
        read[kSecReturnData as String] = true
        var result: CFTypeRef?
        let lookup = SecItemCopyMatching(read as CFDictionary, &result)
        let remove = SecItemDelete(query as CFDictionary)
        let passed = lookup == errSecSuccess && (result as? Data) == value && remove == errSecSuccess
        print(passed ? "Catalyst keychain check passed" : "Catalyst keychain read OSStatus \(lookup), delete OSStatus \(remove)")
        return passed
    }
    #endif

    private static func value(_ key: String) -> String {
        guard let value = Bundle.main.object(forInfoDictionaryKey: key) as? String,
              !value.contains("$(") else { return "" }
        return value.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
