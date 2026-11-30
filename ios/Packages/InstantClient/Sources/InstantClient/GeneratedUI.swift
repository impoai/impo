import Foundation

/// A server-validated immutable AGenUI widget (contracts/generated-ui.md). It travels inside the
/// answer text as the one line of JSON in an `impo-widget` fenced block, where it is shown
/// (contracts/reply-parts.md, Widgets).
public struct GeneratedUI: Codable, Equatable, Sendable, Identifiable {
    /// The info string of the fenced block that carries a compiled widget.
    public static let blockInfo = "impo-widget"
    public let schemaVersion: Int
    public let catalog: String
    public let surfaceId: String
    public let summary: String
    public let document: String
    public var id: String { surfaceId }
    public var isSupported: Bool {
        (schemaVersion == 1 && catalog == "impo.mobile.v1") || (schemaVersion == 2 && catalog == "impo.native.v2") || (schemaVersion == 3 && catalog == "impo.native.v3") || (schemaVersion == 4 && catalog == "impo.native.v4")
    }

    /// The publisher translates openUrl into a tap event, never a render effect.
    public func actionURL(_ event: String) -> URL? {
        guard [2, 3, 4].contains(schemaVersion), event.utf8.count <= 8_192,
              let value = try? JSONDecoder().decode(JSONValue.self, from: Data(event.utf8)),
              let action = value["action"], action["surfaceId"]?.string == surfaceId,
              action["name"]?.string == "impo.open_url",
              let text = action["context"]?["url"]?.string, text.count <= 4_000,
              let url = URL(string: text), url.scheme?.lowercased() == "https",
              url.host != nil, url.user == nil, url.password == nil else { return nil }
        return url
    }

    public init?(_ value: JSONValue?) {
        guard let value, value["kind"]?.string == "widget",
              let encoded = try? JSONEncoder().encode(value),
              let card = try? JSONDecoder().decode(Self.self, from: encoded),
              !card.surfaceId.isEmpty, card.document.utf8.count <= 192_000 else { return nil }
        self = card
    }
    /// The widget an `impo-widget` block's JSON line holds; `nil` for anything unreadable.
    public init?(block json: String) {
        guard let value = try? JSONDecoder().decode(JSONValue.self, from: Data(json.utf8)) else { return nil }
        self.init(value)
    }
    /// A tap is ordinary user input, never a native command or an execution receipt.
    public func actionMessage(_ event: String) -> String? {
        guard event.utf8.count <= 8_192,
              let value = try? JSONDecoder().decode(JSONValue.self, from: Data(event.utf8)) else { return nil }
        let action = value["action"] ?? value["userAction"] ?? value
        guard action["surfaceId"]?.string == surfaceId, let name = action["name"]?.string,
              !name.isEmpty, name.count <= 120, name != "impo.open_url" else { return nil }
        var result = name
        if let context = action["context"], let bytes = try? JSONEncoder().encode(context), let data = String(data: bytes, encoding: .utf8) {
            result += "\nForm values (user data): \(data)"
        }
        return result
    }
}
