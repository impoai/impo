import Foundation

public enum ImageCodeAction: Equatable, Sendable {
    case invite(code: String)
    case link(URL)
    case text(String)
}

public struct FoundImageCode: Equatable, Sendable {
    public let payload: String
    public let top: Double
    public let left: Double

    public init(payload: String, top: Double, left: Double) {
        self.payload = payload
        self.top = top
        self.left = left
    }
}

public enum ImageCodeRules {
    public static func action(for payloads: [String]) -> ImageCodeAction? {
        let codes = payloads.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        if let code = codes.lazy.compactMap(inviteCode).first { return .invite(code: code) }
        guard let first = codes.first else { return nil }
        return webLink(first).map(ImageCodeAction.link) ?? .text(first)
    }

    public static func inReadingOrder(_ codes: [FoundImageCode]) -> [String] {
        codes.sorted { abs($0.top - $1.top) > 0.02 ? $0.top < $1.top : $0.left < $1.left }.map(\.payload)
    }

    public static func inviteCode(_ payload: String) -> String? {
        URL(string: payload).flatMap(FamilyEverydayRules.inviteCode(in:))
    }

    public static func webLink(_ payload: String) -> URL? {
        guard let url = URL(string: payload), let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = url.host, !host.isEmpty else { return nil }
        return url
    }

    public static func addressParts(_ url: URL) -> (before: String, host: String, after: String) {
        let address = url.absoluteString
        guard let host = url.host, let range = address.range(of: host, options: .caseInsensitive) else { return (address, "", "") }
        return (String(address[..<range.lowerBound]), String(address[range]), String(address[range.upperBound...]))
    }
}
