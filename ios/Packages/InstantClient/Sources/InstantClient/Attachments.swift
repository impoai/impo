import Foundation

public struct UploadedAttachment: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let name: String
    public let mediaType: String
    public let sizeBytes: Int
    public let status: String
    /// The small JPEG the uploading client made for an image (contracts/attachments.md, Images); nil for other files.
    public let preview: AttachmentPreview?
    /// A video's duration and upright size (contracts/attachments.md, Videos); nil for other files.
    public let video: AttachmentVideo?
    public var deliveredFile: DeliveredFile {
        DeliveredFile(fileId: "upload_" + id, name: name, mediaType: mediaType, sizeBytes: sizeBytes, preview: preview, video: video)
    }

    enum CodingKeys: String, CodingKey { case id, name, mediaType, sizeBytes, status, preview, video }
}

extension UploadedAttachment {
    /// A malformed preview is dropped; the attachment itself still decodes.
    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        name = try container.decode(String.self, forKey: .name)
        mediaType = try container.decode(String.self, forKey: .mediaType)
        sizeBytes = try container.decode(Int.self, forKey: .sizeBytes)
        status = try container.decode(String.self, forKey: .status)
        preview = (try? container.decodeIfPresent(AttachmentPreview.self, forKey: .preview)) ?? nil
        video = (try? container.decodeIfPresent(AttachmentVideo.self, forKey: .video)) ?? nil
    }
}

/// An uploaded video's description (contracts/client-protocol.md, `DeliveredFile.video`): its duration and its upright
/// size in pixels.
public struct AttachmentVideo: Codable, Equatable, Hashable, Sendable {
    public let durationMs: Int
    public let width: Int
    public let height: Int

    /// The server's ranges: 1 ms to 24 hours, 1–16,384 px per side.
    public static let maxDurationMs = 86_400_000
    public static let maxPixels = 16_384

    /// Nil unless every value is in range.
    public init?(durationMs: Int, width: Int, height: Int) {
        guard (1...Self.maxDurationMs).contains(durationMs), (1...Self.maxPixels).contains(width), (1...Self.maxPixels).contains(height) else { return nil }
        self.durationMs = durationMs; self.width = width; self.height = height
    }

    init?(_ data: JSONValue?) {
        guard let data, case .number(let duration)? = data["durationMs"], case .number(let width)? = data["width"], case .number(let height)? = data["height"],
              [duration, width, height].allSatisfy({ $0 == $0.rounded() && abs($0) <= 1_000_000_000 }) else { return nil }
        self.init(durationMs: Int(duration), width: Int(width), height: Int(height))
    }

    enum CodingKeys: String, CodingKey { case durationMs, width, height }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        guard let video = AttachmentVideo(durationMs: try container.decode(Int.self, forKey: .durationMs),
                                          width: try container.decode(Int.self, forKey: .width),
                                          height: try container.decode(Int.self, forKey: .height)) else {
            throw DecodingError.dataCorruptedError(forKey: .durationMs, in: container, debugDescription: "Not a valid video description")
        }
        self = video
    }
}

/// A signed link to play a video from storage (`GET /files/{fileId}/stream`). It carries no Impo credentials; fetch a
/// new one once it is about to expire.
public struct VideoStreamLink: Decodable, Equatable, Sendable {
    public let url: URL
    public let expiresAt: Date

    public init(url: URL, expiresAt: Date) { self.url = url; self.expiresAt = expiresAt }

    /// True while the link has more than `margin` seconds left.
    public func isFresh(at now: Date = Date(), margin: TimeInterval = 60) -> Bool { expiresAt.timeIntervalSince(now) > margin }

    enum CodingKeys: String, CodingKey { case url, expiresAt }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let url = try container.decode(URL.self, forKey: .url)
        guard url.scheme == "https", let expiresAt = ReadStateRules.date(try container.decode(String.self, forKey: .expiresAt)) else {
            throw DecodingError.dataCorruptedError(forKey: .url, in: container, debugDescription: "Not a valid stream link")
        }
        self.url = url; self.expiresAt = expiresAt
    }
}

/// An uploaded image's preview (contracts/client-protocol.md, `DeliveredFile.preview`): a JPEG of at most 640 px per
/// side that every thumbnail loads instead of the original.
public struct AttachmentPreview: Codable, Equatable, Hashable, Sendable {
    public let fileId: String
    public let width: Int
    public let height: Int

    /// The name a preview has in the download cache; the server never names it.
    public static let localName = "preview.jpg"

    /// Nil unless `fileId` is path-safe and both sides are 1–640 px.
    public init?(fileId: String, width: Int, height: Int) {
        guard fileId.range(of: "^[A-Za-z0-9_-]{1,256}$", options: .regularExpression) != nil,
              (1...ImageEncoder.previewPixels).contains(width), (1...ImageEncoder.previewPixels).contains(height) else { return nil }
        self.fileId = fileId; self.width = width; self.height = height
    }

    init?(_ data: JSONValue?) {
        guard let data, let fileId = data["fileId"]?.string,
              case .number(let width)? = data["width"], case .number(let height)? = data["height"],
              width == width.rounded(), height == height.rounded(), abs(width) <= 1_000_000, abs(height) <= 1_000_000 else { return nil }
        self.init(fileId: fileId, width: Int(width), height: Int(height))
    }

    enum CodingKeys: String, CodingKey { case fileId, width, height }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        guard let preview = AttachmentPreview(fileId: try container.decode(String.self, forKey: .fileId),
                                              width: try container.decode(Int.self, forKey: .width),
                                              height: try container.decode(Int.self, forKey: .height)) else {
            throw DecodingError.dataCorruptedError(forKey: .fileId, in: container, debugDescription: "Not a valid preview")
        }
        self = preview
    }
}

public struct AttachmentUploadTicket: Decodable, Sendable {
    public let status: String
    public let url: URL?
    public let headers: [String: String]?
    public let file: UploadedAttachment?
}
