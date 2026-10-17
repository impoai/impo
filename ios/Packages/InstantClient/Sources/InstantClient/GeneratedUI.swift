import Foundation

/// Server-validated immutable AGenUI card. Unknown catalogs remain readable as summaries.
public struct GeneratedUI: Codable, Equatable, Sendable, Identifiable {
    public let schemaVersion: Int
    public let catalog: String
    public let surfaceId: String
    public let title: String
    public let summary: String
    public let height: Int
    public let document: String
    public var id: String { surfaceId }
    public var isSupported: Bool { schemaVersion == 1 && catalog == "impo.mobile.v1" }

    public init?(_ value: JSONValue?) {
        guard let value, value["kind"]?.string == "generated_ui",
              let encoded = try? JSONEncoder().encode(value),
              let card = try? JSONDecoder().decode(Self.self, from: encoded),
              !card.surfaceId.isEmpty, !card.title.isEmpty, (160...720).contains(card.height),
              card.document.utf8.count <= 192_000 else { return nil }
        self = card
    }
    public static func from(_ part: JSONValue) -> GeneratedUI? {
        guard part["type"]?.string == "dynamic-tool", part["toolName"]?.string == "impo_publish_ui",
              part["state"]?.string == "output-available" else { return nil }
        return GeneratedUI(part["output"])
    }
    /// A tap is ordinary user input, never a native command or an execution receipt.
    public func actionMessage(_ event: String) -> String? {
        guard event.utf8.count <= 8_192,
              let value = try? JSONDecoder().decode(JSONValue.self, from: Data(event.utf8)) else { return nil }
        let action = value["action"] ?? value["userAction"] ?? value
        guard action["surfaceId"]?.string == surfaceId, let name = action["name"]?.string,
              !name.isEmpty, name.count <= 120 else { return nil }
        var result = "\(title): \(name)"
        if let context = action["context"], let bytes = try? JSONEncoder().encode(context), let data = String(data: bytes, encoding: .utf8) {
            result += "\nForm values (user data): \(data)"
        }
        return result
    }
}
