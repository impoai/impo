import Foundation
import InstantClient

struct ToymixLink: Hashable, Sendable {
    let game: String
    let url: URL
    let carriesScore: Bool

    init?(_ url: URL) {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              parts.scheme?.lowercased() == "https", parts.user == nil, parts.password == nil,
              parts.port == nil || parts.port == 443 else { return nil }
        let prefix: String
        switch parts.host?.lowercased() {
        case "games.toymix.app": prefix = "/"
        case "toymix.app": prefix = parts.percentEncodedPath.hasPrefix("/agents/") ? "/agents/" : "/play/"
        case "impo.ai": prefix = "/fiddle/g/"
        default: return nil
        }
        guard parts.percentEncodedPath.hasPrefix(prefix) else { return nil }
        var id = parts.percentEncodedPath.dropFirst(prefix.count)
        if id.last == "/" { id = id.dropLast() }
        guard ToymixCard.validID(String(id)) else { return nil }
        game = String(id)
        self.url = url
        carriesScore = parts.queryItems?.contains { $0.name == "s" && $0.value?.isEmpty == false } == true
    }
}

struct ToymixShare: Identifiable, Equatable, Sendable {
    enum Source: Equatable, Sendable {
        case message(MiniGameLink, id: String)
        case web(ToymixLink)
    }

    let id: String
    let sequence: Int
    let title: String?
    let source: Source

    var displayName: String {
        if let title, !title.isEmpty { return title }
        switch id {
        case "five": return String(localized: "Five in a Row")
        case "sketch": return String(localized: "Draw & Guess")
        case _ where id.hasPrefix("u-"): return String(localized: "Toymix")
        default: return id.replacingOccurrences(of: "-", with: " ").capitalized
        }
    }

    private static let detector = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.link.rawValue)

    static func read(_ message: ConversationMessage) -> [Self] {
        guard message.sequence > 0, message.status == "completed", message.role == "user",
              !message.bodyUnavailable, message.author?.kind != "gadget", message.gadget == nil,
              message.call == nil, message.sticker == nil, message.driveFile == nil else { return [] }
        if let link = message.miniGame {
            return [Self(id: link.game, sequence: message.sequence, title: message.miniGameTitle,
                         source: .message(link, id: message.id))]
        }
        guard message.miniGameMessage == nil else { return [] }
        return links(in: message.text).map { link in
            Self(id: link.game, sequence: message.sequence, title: nil, source: .web(link))
        }
    }

    static func caption(in text: String, game: String) -> String? {
        var lines = text.trimmingCharacters(in: .whitespacesAndNewlines)
            .split(omittingEmptySubsequences: false, whereSeparator: \.isNewline)
        guard lines.count <= 3, lines.first?.hasPrefix(">") != true, let index = lines.firstIndex(where: {
            let address = $0.trimmingCharacters(in: .whitespaces)
            guard !address.contains(where: \.isWhitespace), let url = URL(string: address) else { return false }
            return ToymixLink(url)?.game == game
        }) else { return nil }
        lines.remove(at: index)
        let caption = lines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
        guard caption.utf16.count <= 240, MessageLinks.find(caption).isEmpty else { return nil }
        return caption
    }

    static func links(in text: String) -> [ToymixLink] {
        guard text.localizedCaseInsensitiveContains("toymix.app") ||
              text.localizedCaseInsensitiveContains("impo.ai/fiddle/g/") else { return [] }
        let range = NSRange(text.startIndex..., in: text)
        return detector?.matches(in: text, range: range).compactMap { match in
            guard let raw = Range(match.range, in: text), text[raw].lowercased().hasPrefix("https://"),
                  let url = match.url else { return nil }
            return ToymixLink(url)
        } ?? []
    }
}

struct ToymixHistory: Sendable {
    private var latest: [String: ToymixShare] = [:]
    var gap: MessageSyncGap?

    var games: [ToymixShare] {
        latest.values.sorted { $0.sequence == $1.sequence ? $0.id < $1.id : $0.sequence > $1.sequence }
    }

    mutating func add(_ message: ConversationMessage) {
        for share in ToymixShare.read(message) where share.sequence > (latest[share.id]?.sequence ?? 0) {
            latest[share.id] = share
        }
    }

    static func legacy(scope: String) async throws -> Self {
        let snapshot = try ConversationStore(scope: scope, createIfMissing: false).mainChatSnapshot()
        var history = Self()
        for (message, _) in snapshot?.rows ?? [] { history.add(message) }
        return history
    }
}
