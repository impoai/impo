import Foundation
import CryptoKit

/// The sticker catalog (contracts/stickers.md): the built-in packs, each sticker a file under `base`.
/// Published at `https://impo.ai/stickers/v1/catalog.json`; the server accepts only its ids.
public struct StickerCatalog: Codable, Equatable, Sendable {
    public static let address = URL(string: "https://impo.ai/stickers/v1/catalog.json")!

    public struct Sticker: Codable, Equatable, Sendable, Identifiable {
        public let id: String
        /// What a client without the file, an older client, the alert and the agent show.
        public let emoji: String
        public let name: String
        /// `tgs`: a gzipped Lottie JSON animation. A client shows the emoji for a format it does not know.
        public let format: String
        public let file: String
        /// The file's SHA-256 in lower-case hex: a kept file never differs from it.
        public let sha256: String
        public let bytes: Int

        public init(id: String, emoji: String, name: String, format: String, file: String, sha256: String, bytes: Int) {
            self.id = id; self.emoji = emoji; self.name = name; self.format = format; self.file = file; self.sha256 = sha256; self.bytes = bytes
        }
    }

    public struct Pack: Codable, Equatable, Sendable, Identifiable {
        public let id: String
        public let title: String
        public let stickers: [Sticker]
    }

    public let version: Int
    public let base: String
    /// The credit the art's license asks for, shown at the end of the sticker panel.
    public let credit: String
    public let source: String?
    public let packs: [Pack]

    /// Every sticker by id.
    public func index() -> [String: Sticker] {
        Dictionary(packs.flatMap(\.stickers).map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
    }

    /// Where a sticker's file is; nil for a file outside https.
    public func url(_ sticker: Sticker) -> URL? {
        guard let url = URL(string: sticker.file, relativeTo: URL(string: base))?.absoluteURL, url.scheme == "https" else { return nil }
        return url
    }
}

/// Rules the sticker panel and the player share (contracts/stickers.md).
public enum StickerRules {
    /// How many stickers Recent keeps.
    public static let recentLimit = 20

    /// Recent after sending `id`: it moves to the front, and the list keeps `recentLimit`.
    public static func recent(_ list: [String], sending id: String) -> [String] {
        Array(([id] + list.filter { $0 != id }).prefix(recentLimit))
    }

    /// Recent as the panel shows it: only ids the catalog has.
    public static func shownRecent(_ list: [String], index: [String: StickerCatalog.Sticker]) -> [StickerCatalog.Sticker] {
        list.compactMap { index[$0] }
    }

    /// The file is this sticker's: its SHA-256 is the catalog's.
    public static func matches(_ data: Data, _ sticker: StickerCatalog.Sticker) -> Bool {
        sha256(data) == sticker.sha256.lowercased()
    }

    public enum FileError: Error, Equatable { case notGzip, damaged }

    /// The Lottie JSON inside a `tgs` file: one gzip member (RFC 1952) holding raw DEFLATE.
    public static func lottieJSON(tgs data: Data) throws -> Data {
        let bytes = [UInt8](data)
        guard bytes.count >= 18, bytes[0] == 0x1f, bytes[1] == 0x8b, bytes[2] == 8 else { throw FileError.notGzip }
        let flags = bytes[3]
        var offset = 10
        if flags & 0x04 != 0 {
            guard offset + 2 <= bytes.count else { throw FileError.damaged }
            offset += 2 + Int(bytes[offset]) + Int(bytes[offset + 1]) << 8
        }
        for flag in [UInt8(0x08), 0x10] where flags & flag != 0 {
            guard let end = bytes[min(offset, bytes.count)...].firstIndex(of: 0) else { throw FileError.damaged }
            offset = end + 1
        }
        if flags & 0x02 != 0 { offset += 2 }
        guard offset < bytes.count - 8 else { throw FileError.damaged }
        let trailer = bytes.count - 8
        let size = UInt32(bytes[trailer + 4]) | UInt32(bytes[trailer + 5]) << 8 | UInt32(bytes[trailer + 6]) << 16 | UInt32(bytes[trailer + 7]) << 24
        guard let json = try? (Data(bytes[offset..<trailer]) as NSData).decompressed(using: .zlib) as Data,
              UInt32(truncatingIfNeeded: json.count) == size else { throw FileError.damaged }
        return json
    }
}

/// A sticker the agent made for this person or Group (contracts/stickers.md, Made stickers). Its file is read
/// through the API with the reader's own access, never from the public catalog.
public struct MadeSticker: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let emoji: String
    public let title: String
    public let sha256: String
    public let bytes: Int
    public let createdAt: String

    public init(id: String, emoji: String, title: String, sha256: String, bytes: Int, createdAt: String) {
        self.id = id; self.emoji = emoji; self.title = title; self.sha256 = sha256; self.bytes = bytes; self.createdAt = createdAt
    }

    /// The same sticker as the panel and the player list catalog stickers.
    public var sticker: StickerCatalog.Sticker {
        StickerCatalog.Sticker(id: id, emoji: emoji, name: title, format: "tgs", file: id, sha256: sha256, bytes: bytes)
    }
}

public extension StickerRules {
    /// A made sticker's id: `made/` and 24 lower-case hex digits.
    static func isMade(_ id: String) -> Bool {
        id.count == 29 && id.hasPrefix("made/") && id.dropFirst(5).allSatisfy { ("0"..."9").contains($0) || ("a"..."f").contains($0) }
    }

    /// The sticker id in a reply's sticker link (contracts/reply-parts.md, Sticker links): `ai.impo://sticker/<id>`.
    static func linkedSticker(_ address: String) -> String? {
        let prefix = "ai.impo://sticker/"
        guard address.hasPrefix(prefix) else { return nil }
        let id = String(address.dropFirst(prefix.count))
        return isMade(id) ? id : nil
    }

    /// The file's SHA-256 in lower-case hex.
    static func sha256(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }
}

public extension InstantClient {
    /// A made sticker's file, checked against the SHA-256 the server names for it.
    func madeStickerFile(_ id: String) async throws -> Data {
        guard StickerRules.isMade(id) else { throw InstantClientError.invalidIdentifier }
        var request = try await makeRequest("GET", ["stickers", "made", String(id.dropFirst(5)), "file"])
        request.setValue(nil, forHTTPHeaderField: "Content-Type")
        let (data, response) = try await authorizedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
        guard (200..<300).contains(http.statusCode) else { throw decodeError(data: data, statusCode: http.statusCode) }
        let tag = (http.value(forHTTPHeaderField: "ETag") ?? "").trimmingCharacters(in: CharacterSet(charactersIn: "\"W/"))
        guard data.count <= 65_536, StickerRules.sha256(data) == tag.lowercased() else { throw InstantClientError.invalidResponse }
        return data
    }
}

public struct SavedSticker: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let emoji: String
    public let title: String
    public let sha256: String?
    public let bytes: Int?
    public let addedAt: String

    public init(id: String, emoji: String, title: String, sha256: String? = nil, bytes: Int? = nil, addedAt: String) {
        self.id = id; self.emoji = emoji; self.title = title; self.sha256 = sha256; self.bytes = bytes; self.addedAt = addedAt
    }
}

public struct SavedStickerList: Codable, Equatable, Sendable {
    public let stickers: [SavedSticker]
    public let limit: Int

    public init(stickers: [SavedSticker], limit: Int) { self.stickers = stickers; self.limit = limit }
}

public extension InstantClient {
    func savedStickers() async throws -> SavedStickerList {
        try await send("GET", ["stickers", "saved"])
    }

    func saveSticker(_ id: String) async throws {
        struct Status: Decodable { let status: String }
        let _: Status = try await send("PUT", ["stickers", "saved"] + id.split(separator: "/").map(String.init))
    }

    func removeSavedSticker(_ id: String) async throws {
        struct Status: Decodable { let status: String }
        let _: Status = try await send("DELETE", ["stickers", "saved"] + id.split(separator: "/").map(String.init))
    }
}
