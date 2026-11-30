import Foundation
import CoreGraphics
import ImageIO
import UniformTypeIdentifiers

/// The one image encoder of the iOS app (contracts/attachments.md, Images; Family photos in
/// contracts/family-everyday.md). It writes an upright JPEG with no EXIF, GPS or other metadata, never enlarges a
/// picture, draws transparency on white, and lowers the quality from 0.8 in steps of 0.15 until the JPEG fits.
public enum ImageEncoder {
    public struct Encoded: Equatable, Sendable {
        public let data: Data
        public let width: Int
        public let height: Int
    }

    /// A photo's send copy: at most 2048 px per side, within the 10 MiB upload limit.
    public static let sendPixels = 2048
    public static let sendBytes = 10 * 1024 * 1024
    /// An image's preview and a Family thumbnail: at most 640 px per side and 1 MiB.
    public static let previewPixels = 640
    public static let previewBytes = 1_048_576

    public static func sendCopy(of data: Data) -> Encoded? { encode(data, pixels: sendPixels, bytes: sendBytes) }
    public static func preview(of data: Data) -> Encoded? { encode(data, pixels: previewPixels, bytes: previewBytes) }

    /// How a photo uploads: an animated image (GIF, animated WebP or PNG: more than one frame) keeps its bytes, its type
    /// and its file extension; any other image becomes the send copy. Either way its preview is the first frame.
    public enum PhotoUpload: Equatable, Sendable {
        case original(mediaType: String, fileExtension: String)
        case sendCopy(Encoded)
    }

    /// Nil when ImageIO cannot read the bytes.
    public static func photoUpload(_ data: Data) -> PhotoUpload? {
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
              CGImageSourceGetCount(source) > 0 else { return nil }
        if CGImageSourceGetCount(source) > 1 {
            let type = (CGImageSourceGetType(source) as String?).flatMap { UTType($0) }
            return .original(mediaType: type?.preferredMIMEType ?? "application/octet-stream", fileExtension: type?.preferredFilenameExtension ?? "gif")
        }
        return sendCopy(of: data).map(PhotoUpload.sendCopy)
    }

    /// Decodes only a downscaled copy of the first frame, applying the file's orientation, so a large photo never
    /// becomes a full-size bitmap. Nil when ImageIO cannot read the bytes (SVG, a damaged file).
    public static func encode(_ data: Data, pixels: Int, bytes: Int) -> Encoded? {
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
              CGImageSourceGetCount(source) > 0,
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? Int, let height = properties[kCGImagePropertyPixelHeight] as? Int,
              width > 0, height > 0,
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                  kCGImageSourceCreateThumbnailFromImageAlways: true,
                  kCGImageSourceCreateThumbnailWithTransform: true,
                  kCGImageSourceThumbnailMaxPixelSize: min(pixels, max(width, height)),
                  kCGImageSourceShouldCacheImmediately: true,
              ] as CFDictionary) else { return nil }
        return jpeg(image, bytes: bytes)
    }

    /// An already upright picture at its final size as a JPEG of at most `bytes`, or nil when even quality 0.35 is larger.
    public static func jpeg(_ image: CGImage, bytes: Int) -> Encoded? {
        guard let flat = opaque(image) else { return nil }
        var quality = 0.8
        while quality > 0.3 {
            guard let data = write(flat, quality: quality) else { return nil }
            if data.count <= bytes { return Encoded(data: data, width: flat.width, height: flat.height) }
            quality -= 0.15
        }
        return nil
    }

    /// A JPEG with no properties: ImageIO writes no EXIF, GPS or TIFF dictionaries unless they are passed.
    static func write(_ image: CGImage, quality: Double) -> Data? {
        let data = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(data, "public.jpeg" as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(destination, image, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
        guard CGImageDestinationFinalize(destination) else { return nil }
        return data as Data
    }

    /// JPEG has no transparency: transparent pixels become white, as a browser shows them on a plain page.
    static func opaque(_ image: CGImage) -> CGImage? {
        switch image.alphaInfo {
        case .none, .noneSkipFirst, .noneSkipLast: return image
        default: break
        }
        let rect = CGRect(x: 0, y: 0, width: image.width, height: image.height)
        for space in [image.colorSpace, CGColorSpace(name: CGColorSpace.sRGB)].compactMap({ $0 }) where space.model == .rgb {
            guard let context = CGContext(data: nil, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: 0,
                                          space: space, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { continue }
            context.setFillColor(red: 1, green: 1, blue: 1, alpha: 1)
            context.fill(rect)
            context.draw(image, in: rect)
            if let flat = context.makeImage() { return flat }
        }
        return nil
    }
}
