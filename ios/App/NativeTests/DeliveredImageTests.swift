import XCTest
import UIKit
import ImageIO
import UniformTypeIdentifiers
import InstantClient
@testable import Instant

@MainActor final class DeliveredImageTests: XCTestCase {
    func testExplicitTypesAndGenericFilenameFallback() {
        for (name, type, expected) in [
            ("photo.bin", "IMAGE/JPEG; charset=binary", true),
            ("photo.HEIC", "application/octet-stream", true),
            ("photo.PNG", "", true),
            ("document.jpg", "application/pdf", false),
            ("document.pdf", "application/octet-stream", false)
        ] {
            XCTAssertEqual(DeliveredFile(fileId: "fixture", name: name, mediaType: type, sizeBytes: 1).isPreviewImage, expected)
        }
    }

    func testThumbnailDecodingBoundsMemoryAndHonorsCameraOrientation() async throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".jpg")
        defer { try? FileManager.default.removeItem(at: url) }
        let image = UIGraphicsImageRenderer(size: CGSize(width: 1200, height: 600)).image { context in
            UIColor.green.setFill(); context.fill(CGRect(x: 0, y: 0, width: 1200, height: 600))
        }
        let destination = try XCTUnwrap(CGImageDestinationCreateWithURL(url as CFURL, UTType.jpeg.identifier as CFString, 1, nil))
        CGImageDestinationAddImage(destination, try XCTUnwrap(image.cgImage), [kCGImagePropertyOrientation: 6] as CFDictionary)
        XCTAssertTrue(CGImageDestinationFinalize(destination))
        let decoded = try await DeliveredImageDecoder.load(url, maximumPixels: 320)
        XCTAssertEqual(decoded.size.width, 160, accuracy: 1)
        XCTAssertEqual(decoded.size.height, 320, accuracy: 1)
    }

    func testCorruptImageReturnsAnError() async throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".jpg")
        defer { try? FileManager.default.removeItem(at: url) }
        try Data("not an image".utf8).write(to: url)
        do { _ = try await DeliveredImageDecoder.load(url, maximumPixels: 320); XCTFail("Corrupt images must remain retryable") }
        catch { XCTAssertTrue(error is CocoaError) }
    }

    func testSVGIsDrawnAtItsAspectRatioOnWhite() async throws {
        for (svg, aspect) in [
            ("<svg xmlns='http://www.w3.org/2000/svg' width='200' height='100'><rect x='50' y='25' width='100' height='50' fill='red'/></svg>", 2.0),
            ("<?xml version='1.0'?><svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 100 200'><rect x='25' y='50' width='50' height='100' fill='red'/></svg>", 0.5)
        ] {
            let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".svg")
            defer { try? FileManager.default.removeItem(at: url) }
            try Data(svg.utf8).write(to: url)
            let image = try await DeliveredImageDecoder.load(url, maximumPixels: 320)
            XCTAssertEqual(image.size.width / image.size.height, aspect, accuracy: 0.05)
            let cg = try XCTUnwrap(image.cgImage)
            XCTAssertLessThanOrEqual(max(cg.width, cg.height), 330)
            func pixel(_ x: Double, _ y: Double) throws -> (Int, Int, Int) {
                var rgba = [UInt8](repeating: 0, count: 4)
                let context = try XCTUnwrap(CGContext(data: &rgba, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4,
                                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
                context.draw(cg, in: CGRect(x: -Double(cg.width) * x, y: -Double(cg.height) * (1 - y), width: Double(cg.width), height: Double(cg.height)))
                return (Int(rgba[0]), Int(rgba[1]), Int(rgba[2]))
            }
            let center = try pixel(0.5, 0.5), corner = try pixel(0.05, 0.05)
            XCTAssertTrue(center.0 > 200 && center.1 < 60 && center.2 < 60, "center \(center)")
            XCTAssertTrue(corner.0 > 240 && corner.1 > 240 && corner.2 > 240, "corner \(corner)")
        }
    }
}

@MainActor final class ComposerThumbnailTests: XCTestCase {
    func testComposerImagesFollowTheSentImageRule() {
        for (name, type, expected) in [
            ("Photo-1a2b3c4d.jpg", "image/jpeg", true),
            ("scan.HEIC", "application/octet-stream", true),
            ("screenshot.png", "", true),
            ("report.pdf", "application/pdf", false),
            ("clip.mp4", "video/mp4", false),
            ("notes.txt", "application/octet-stream", false)
        ] {
            XCTAssertEqual(ComposerThumbnail.isImage(name: name, mediaType: type), expected, name)
        }
    }

    func testThumbnailCoversTheTileAtScreenScaleWithoutUpscaling() {
        XCTAssertEqual(ComposerThumbnail.maximumPixelSize(width: 4032, height: 3024, scale: 3), 256)
        XCTAssertEqual(ComposerThumbnail.maximumPixelSize(width: 3024, height: 4032, scale: 3), 256)
        XCTAssertEqual(ComposerThumbnail.maximumPixelSize(width: 1000, height: 1000, scale: 2), 128)
        XCTAssertEqual(ComposerThumbnail.maximumPixelSize(width: 4032, height: 3024, scale: 4), 256)
        XCTAssertEqual(ComposerThumbnail.maximumPixelSize(width: 4032, height: 3024, scale: 0), 86)
        XCTAssertEqual(ComposerThumbnail.maximumPixelSize(width: 100, height: 80, scale: 3), 100)
        XCTAssertEqual(ComposerThumbnail.maximumPixelSize(width: 12000, height: 1000, scale: 3), 1536)
    }

    func testEntriesKeepTheOrderTheyWereAdded() {
        XCTAssertEqual(ComposerThumbnail.ordered(["b", "a", "c"], id: { $0 }, by: ["a", "b", "c"]), ["a", "b", "c"])
        XCTAssertEqual(ComposerThumbnail.ordered(["x", "b", "y", "a"], id: { $0 }, by: ["a", "b"]), ["x", "y", "a", "b"])
    }

    func testThumbnailDecodesDownscaledFromLocalBytesAndHonorsOrientation() async throws {
        let image = UIGraphicsImageRenderer(size: CGSize(width: 1200, height: 600)).image { context in
            UIColor.green.setFill(); context.fill(CGRect(x: 0, y: 0, width: 1200, height: 600))
        }
        let data = NSMutableData()
        let destination = try XCTUnwrap(CGImageDestinationCreateWithData(data as CFMutableData, UTType.jpeg.identifier as CFString, 1, nil))
        CGImageDestinationAddImage(destination, try XCTUnwrap(image.cgImage), [kCGImagePropertyOrientation: 6] as CFDictionary)
        XCTAssertTrue(CGImageDestinationFinalize(destination))
        let result = await ComposerThumbnail.decode(data as Data, scale: 2)
        let decoded = try XCTUnwrap(result)
        XCTAssertEqual(decoded.size.width, 128, accuracy: 1)
        XCTAssertEqual(decoded.size.height, 256, accuracy: 1)
    }

    func testUndecodableBytesGiveNoThumbnail() async {
        let decoded = await ComposerThumbnail.decode(Data("not an image".utf8), scale: 3)
        XCTAssertNil(decoded)
    }
}
