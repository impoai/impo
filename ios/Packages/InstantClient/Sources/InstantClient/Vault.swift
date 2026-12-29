import Foundation

/// A saved website login as the list shows it (contracts/vault.md). The password is never in the list.
public struct VaultLogin: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let name: String
    public let username: String
    public let websites: [String]
    public let updatedAt: String
    public let author: FamilyAuthor?
}
/// One login with its password, read only for the owner's edit screen. Callers keep it in memory only.
public struct VaultLoginDetail: Decodable, Equatable, Sendable, Identifiable {
    public let id: String
    public let name: String
    public let username: String
    public let password: String
    public let websites: [String]
}
public struct VaultSummary: Decodable, Sendable {
    public let enabled: Bool
    public let logins: [VaultLogin]
}
public struct VaultLoginInput: Equatable, Sendable {
    public var name: String
    public var username: String
    /// Nil keeps the saved password on update.
    public var password: String?
    public var websites: [String]
    public init(name: String, username: String, password: String?, websites: [String]) {
        self.name = name; self.username = username; self.password = password; self.websites = websites
    }
    var fields: [String: JSONValue] {
        var body: [String: JSONValue] = ["name": .string(name), "username": .string(username), "websites": .array(websites.map(JSONValue.string))]
        if let password { body["password"] = .string(password) }
        return body
    }
}
/// The add and edit form's values and the rules the server applies to them.
public struct VaultLoginDraft: Equatable, Sendable {
    public var name = ""
    public var username = ""
    public var password = ""
    public var websites = [""]
    public init() {}
    public init(_ login: VaultLoginDetail) {
        name = login.name; username = login.username; password = login.password; websites = login.websites.isEmpty ? [""] : login.websites
    }
    public var cleanWebsites: [String] { websites.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty } }
    public var isValid: Bool {
        let title = name.trimmingCharacters(in: .whitespacesAndNewlines)
        return !title.isEmpty && title.count <= 120 && username.count <= 512 && !password.isEmpty && password.count <= 1024
            && (1...10).contains(cleanWebsites.count) && ![name, username, password].contains { $0.contains("\0") }
    }
    /// An unchanged password is left out, so the server keeps the saved one.
    public func input(savedPassword: String?) -> VaultLoginInput {
        .init(name: name.trimmingCharacters(in: .whitespacesAndNewlines), username: username,
              password: password == savedPassword ? nil : password, websites: cleanWebsites)
    }
}
/// The sign-in form's rules (contracts/personal-browser.md#sign-in-requests).
public enum VaultSignIn {
    /// The saved login a sign-in form updates: the first one whose websites cover the host.
    public static func login(in logins: [VaultLogin], for website: String) -> VaultLogin? {
        logins.first { $0.websites.contains { website == $0 || website.hasSuffix(".\($0)") } }
    }
    /// The follow-up the form sends; it names the website, never the login.
    public static func message(_ website: String) -> String { String(localized: "I saved my login for \(website). Please sign in.", bundle: .module) }
}
public extension InstantClient {
    func vault() async throws -> VaultSummary { try await send("GET", ["vault"]) }
    func vaultLogin(_ id: String) async throws -> VaultLoginDetail { try await send("GET", ["vault", "logins", id]) }
    /// The caller keeps `id` for retries; a repeated create returns the same login.
    func createVaultLogin(id: String, _ value: VaultLoginInput) async throws -> VaultLogin {
        var body = value.fields; body["id"] = .string(id)
        return try await send("POST", ["vault", "logins"], body: .object(body))
    }
    func updateVaultLogin(_ id: String, _ value: VaultLoginInput) async throws -> VaultLogin {
        try await send("PUT", ["vault", "logins", id], body: .object(value.fields))
    }
    func deleteVaultLogin(_ id: String) async throws {
        struct Receipt: Decodable { let deleted: Bool }
        let _: Receipt = try await send("DELETE", ["vault", "logins", id])
    }
}
