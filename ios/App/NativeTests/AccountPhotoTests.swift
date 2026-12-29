import ImageIO
import UIKit
import XCTest
@testable import Instant

final class AccountPhotoTests: XCTestCase {
    func testLandscapeAndPortraitFillTheCenterFrameAtFit() throws {
        let landscape = try XCTUnwrap(AvatarCropGeometry(pixels: CGSize(width: 4000, height: 3000)))
        let portrait = try XCTUnwrap(AvatarCropGeometry(pixels: CGSize(width: 2000, height: 3000)))
        XCTAssertEqual(landscape.sourceRect(for: AvatarCropPosition()), CGRect(x: 500, y: 0, width: 3000, height: 3000))
        XCTAssertEqual(portrait.sourceRect(for: AvatarCropPosition()), CGRect(x: 0, y: 500, width: 2000, height: 2000))
        XCTAssertNil(AvatarCropGeometry(pixels: .zero))
        XCTAssertNil(AvatarCropGeometry(pixels: CGSize(width: CGFloat.infinity, height: 512)))
    }

    func testZoomAndDragMapTheFrameToSourcePixels() throws {
        let geometry = try XCTUnwrap(AvatarCropGeometry(pixels: CGSize(width: 4096, height: 3072)))
        let position = geometry.adjusted(AvatarCropPosition(), zoom: 2, drag: CGSize(width: 0.25, height: -0.125))
        XCTAssertEqual(geometry.sourceRect(for: position), CGRect(x: 896, y: 960, width: 1536, height: 1536))
        let anchored = geometry.adjusted(AvatarCropPosition(), zoom: 2, anchor: CGSize(width: 0.25, height: 0.125))
        XCTAssertEqual(anchored.offset, CGSize(width: -0.25, height: -0.125))
    }

    func testDoubleTapKeepsThePointUnderTheFingerAndReturnsToFit() throws {
        let geometry = try XCTUnwrap(AvatarCropGeometry(pixels: CGSize(width: 4096, height: 3072)))
        let canvas = CGSize(width: 400, height: 500)
        let tap = CGPoint(x: 280, y: 210)
        let zoomed = geometry.doubleTapped(AvatarCropPosition(), at: tap, canvas: canvas, frameSide: 320)
        XCTAssertEqual(zoomed, AvatarCropPosition(zoom: 2, offset: CGSize(width: -0.25, height: 0.125)))
        XCTAssertEqual(geometry.sourceRect(for: zoomed), CGRect(x: 1664, y: 576, width: 1536, height: 1536))
        XCTAssertEqual(geometry.doubleTapped(zoomed, at: tap, canvas: canvas, frameSide: 320), AvatarCropPosition())
        let edge = geometry.doubleTapped(AvatarCropPosition(), at: .zero, canvas: canvas, frameSide: 320)
        let rect = geometry.sourceRect(for: edge)
        XCTAssertEqual(rect.minY, 0)
        XCTAssertTrue(CGRect(origin: .zero, size: geometry.pixels).contains(rect))
    }

    func testZoomAndPanClampToPixelLimitsWithoutEmptyEdges() throws {
        let geometry = try XCTUnwrap(AvatarCropGeometry(pixels: CGSize(width: 4000, height: 3000)))
        let far = AvatarCropPosition(zoom: 10, offset: CGSize(width: 10, height: -10))
        let near = AvatarCropPosition(zoom: 0.5, offset: CGSize(width: -10, height: 10))
        XCTAssertEqual(geometry.maximumZoom, 3000 / 1024.0)
        let pixelTolerance: CGFloat = 0.000001
        for (position, expected) in [(far, CGRect(x: 0, y: 1976, width: 1024, height: 1024)),
                                     (near, CGRect(x: 1000, y: 0, width: 3000, height: 3000))] {
            let rect = geometry.sourceRect(for: position)
            XCTAssertEqual(rect.minX, expected.minX, accuracy: pixelTolerance)
            XCTAssertEqual(rect.minY, expected.minY, accuracy: pixelTolerance)
            XCTAssertEqual(rect.width, expected.width, accuracy: pixelTolerance)
            XCTAssertEqual(rect.height, expected.height, accuracy: pixelTolerance)
            XCTAssertTrue(CGRect(origin: .zero, size: geometry.pixels).contains(rect))
        }
        XCTAssertEqual(AvatarCropGeometry(pixels: CGSize(width: 8000, height: 7000))?.maximumZoom, 5)
    }

    func testAccessibilityZoomFormatsFitAndMaximumWithoutLayout() throws {
        let geometry = try XCTUnwrap(AvatarCropGeometry(pixels: CGSize(width: 4000, height: 3000)))
        let initialPosition = AvatarCropPosition()
        let fit = geometry.adjusted(initialPosition, zoom: 1)
        for locale in [Locale(identifier: "en_US"), Locale(identifier: "zh_Hans"), Locale(identifier: "zh_Hant")] {
            XCTAssertEqual(geometry.accessibilityZoomValue(for: initialPosition.zoom, locale: locale), "100%")
            XCTAssertEqual(geometry.accessibilityZoomValue(for: fit.zoom, locale: locale), "100%")
            XCTAssertEqual(geometry.accessibilityZoomValue(for: geometry.maximumZoom, locale: locale), "293%")
            XCTAssertEqual(geometry.accessibilityZoomValue(for: .nan, locale: locale), "100%")
        }
    }

    @MainActor func testEncodedJPEGUsesPixelDimensionsAndHasASquareOutput() throws {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 2
        let image = UIGraphicsImageRenderer(size: CGSize(width: 900, height: 700), format: format).image { context in
            context.cgContext.setFillColor(UIColor.systemBlue.cgColor)
            context.fill(CGRect(x: 0, y: 0, width: 900, height: 700))
        }
        let original = try XCTUnwrap(image.cgImage)
        let rotated = UIImage(cgImage: original, scale: 2, orientation: .right)
        let source = try XCTUnwrap(AvatarCropSource(image: rotated))
        XCTAssertEqual(source.geometry.pixels, CGSize(width: 1400, height: 1800))
        let jpeg = source.jpeg(for: AvatarCropPosition())
        XCTAssertEqual(Array(jpeg.prefix(2)), [0xFF, 0xD8])
        let result = try XCTUnwrap(UIImage(data: jpeg))
        XCTAssertEqual(result.imageOrientation, .up)
        XCTAssertEqual(result.cgImage?.width, 1024)
        XCTAssertEqual(result.cgImage?.height, 1024)
    }

    @MainActor func testSmallSourceStaysAtNativeSizeAndLosesLocationMetadata() throws {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: CGSize(width: 128, height: 64), format: format).image { context in
            context.cgContext.setFillColor(UIColor.systemBlue.cgColor)
            context.fill(CGRect(x: 0, y: 0, width: 128, height: 64))
        }
        let bytes = NSMutableData()
        let destination = try XCTUnwrap(CGImageDestinationCreateWithData(bytes as CFMutableData, "public.jpeg" as CFString, 1, nil))
        let gps: [CFString: Any] = [kCGImagePropertyGPSLatitude: 30, kCGImagePropertyGPSLatitudeRef: "N",
                                    kCGImagePropertyGPSLongitude: 120, kCGImagePropertyGPSLongitudeRef: "E"]
        CGImageDestinationAddImage(destination, try XCTUnwrap(image.cgImage), [kCGImagePropertyGPSDictionary: gps] as CFDictionary)
        XCTAssertTrue(CGImageDestinationFinalize(destination))
        let input = try XCTUnwrap(CGImageSourceCreateWithData(bytes as CFData, nil))
        let inputProperties = CGImageSourceCopyPropertiesAtIndex(input, 0, nil) as? [CFString: Any]
        XCTAssertNotNil(inputProperties?[kCGImagePropertyGPSDictionary])
        let source = try XCTUnwrap(AvatarCropSource(image: XCTUnwrap(UIImage(data: bytes as Data))))
        XCTAssertEqual(source.geometry.maximumZoom, 1)
        let jpeg = source.jpeg(for: AvatarCropPosition(zoom: 2))
        let output = try XCTUnwrap(CGImageSourceCreateWithData(jpeg as CFData, nil))
        let properties = try XCTUnwrap(CGImageSourceCopyPropertiesAtIndex(output, 0, nil) as? [CFString: Any])
        XCTAssertEqual(properties[kCGImagePropertyPixelWidth] as? Int, 64)
        XCTAssertEqual(properties[kCGImagePropertyPixelHeight] as? Int, 64)
        XCTAssertNil(properties[kCGImagePropertyGPSDictionary])
    }

    func testUploadRetriesThePreparedImageAndBlocksOverlappingChanges() {
        let bytes = Data([1, 2, 3])
        var state = AccountPhotoState()
        XCTAssertEqual(state.upload(bytes), .change(.upload(bytes)))
        XCTAssertTrue(state.isBusy)
        XCTAssertNil(state.upload(bytes))
        XCTAssertNil(state.remove())
        state.failed()
        XCTAssertFalse(state.isBusy)
        XCTAssertTrue(state.canRetry)
        XCTAssertEqual(state.retry(), .change(.upload(bytes)))
        XCTAssertFalse(state.canRetry)
        XCTAssertTrue(state.isBusy)
    }

    func testRemoveAndUploadRefreshRetriesNeverRepeatAcceptedWrites() {
        let bytes = Data([1, 2, 3])
        for change in [AccountPhotoState.Change.upload(bytes), .remove] {
            var state = AccountPhotoState()
            switch change {
            case .upload(let data):
                XCTAssertEqual(state.upload(data), .change(change))
            case .remove:
                XCTAssertEqual(state.remove(), .change(.remove))
                state.failed()
                XCTAssertEqual(state.retry(), .change(.remove))
            }
            state.refreshAfterChange()
            state.failed()
            XCTAssertEqual(state.retry(), .refresh(change))
            state.finish()
            XCTAssertEqual(state.phase, .idle)
            XCTAssertNil(state.retry())
        }
    }

}
