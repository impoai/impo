import Foundation

public struct BrowserCard: Codable, Equatable, Sendable, Identifiable {
    /// The agent asked for a login to this Vault host; the card shows a sign-in form (contracts/personal-browser.md).
    public struct SignIn: Codable, Equatable, Sendable { public let website: String }
    public let browserId: String
    public let title: String
    public var signIn: SignIn?
    public var id: String { browserId }
    public init?(_ value: JSONValue?) {
        guard value?["kind"]?.string == "browser", let id = value?["browserId"]?.string,
              UUID(uuidString: id) != nil, let title = value?["title"]?.string else { return nil }
        self.browserId = id; self.title = title
        if let website = value?["signIn"]?["website"]?.string, !website.isEmpty { signIn = SignIn(website: website) }
    }
    public static func from(_ part: JSONValue) -> BrowserCard? {
        guard part["type"]?.string == "dynamic-tool", part["toolName"]?.string == "impo_browser",
              part["state"]?.string == "output-available" else { return nil }
        return BrowserCard(part["output"])
    }
    public static func unique(_ cards: [BrowserCard]) -> [BrowserCard] {
        cards.reduce(into: []) { result, card in
            // A later observe in the same reply keeps the sign-in request it follows.
            if let index = result.firstIndex(where: { $0.id == card.id }) {
                var latest = card; latest.signIn = card.signIn ?? result[index].signIn; result[index] = latest
            }
            else { result.append(card) }
        }
    }
}
public struct PersonalBrowserStatus: Decodable, Equatable, Sendable {
    public let enabled: Bool
    public let status: String
    public let generation: String?
    public let controllerId: String?
    public let controlMode: String?
    public let title: String?
    public let submissionId: String?
    public let expiresAt: String?
    public let error: String?
    public var humanControl: Bool { status == "ready" && controlMode == "human" }
}
public struct BrowserViewer: Decodable, Sendable {
    public struct Page: Decodable, Sendable, Identifiable {
        public let id: String
        public let title: String
        public let url: String
    }
    public let url: String
    public let generation: String
    public let pageId: String?
    public let pages: [Page]?
    public let refreshAfterSeconds: Int?
}
public struct BrowserPreview: Decodable, Sendable {
    public let available: Bool
    public let image: String?
    public let url: String?
    public let title: String?
}
extension InstantClient {
    public func browserStatus() async throws -> PersonalBrowserStatus { try await send("GET", ["browser"]) }
    public func browserPreview() async throws -> BrowserPreview { try await send("GET", ["browser", "preview"]) }
    public func browserControl(_ action: String, controllerId: String, clientMessageId: String? = nil) async throws -> PersonalBrowserStatus {
        var body: [String: JSONValue] = ["controllerId": .string(controllerId)]
        if let clientMessageId { body["clientMessageId"] = .string(clientMessageId) }
        return try await send("POST", ["browser", action], body: .object(body))
    }
    public func browserViewer(controllerId: String, generation: String, pageId: String? = nil) async throws -> BrowserViewer {
        var body: [String: JSONValue] = ["controllerId": .string(controllerId), "generation": .string(generation)]
        if let pageId { body["pageId"] = .string(pageId) }
        return try await send("POST", ["browser", "viewer"], body: .object(body))
    }
    public func browserInput(controllerId: String, generation: String, pageId: String, command: JSONValue) async throws {
        let _: JSONValue = try await send("POST", ["browser", "input"], body: .object([
            "controllerId": .string(controllerId), "generation": .string(generation), "pageId": .string(pageId), "command": command,
        ]))
    }
}
