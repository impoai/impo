import Foundation
import XCTest
import CoreGraphics
import ImageIO
import UniformTypeIdentifiers
@testable import InstantClient

final class ImagePreviewTests: XCTestCase {
    func testSendCopyAndPreviewKeepTheShapeAndNeverEnlarge() throws {
        let large = try file([picture(width: 3000, height: 2000)], type: .png)
        let copy = try XCTUnwrap(ImageEncoder.sendCopy(of: large))
        XCTAssertEqual(copy.width, 2048)
        XCTAssertTrue((1365...1366).contains(copy.height))
        XCTAssertEqual(try facts(copy.data).type, "public.jpeg")
        XCTAssertEqual(try facts(copy.data).size, [copy.width, copy.height])
        let preview = try XCTUnwrap(ImageEncoder.preview(of: large))
        XCTAssertEqual(preview.width, 640)
        XCTAssertTrue((426...427).contains(preview.height))
        XCTAssertLessThanOrEqual(preview.data.count, ImageEncoder.previewBytes)

        let small = try file([picture(width: 500, height: 300)], type: .png)
        XCTAssertEqual(ImageEncoder.sendCopy(of: small).map { [$0.width, $0.height] }, [500, 300])
        XCTAssertEqual(ImageEncoder.preview(of: small).map { [$0.width, $0.height] }, [500, 300])
    }

    func testOrientationIsAppliedAndMetadataIsDropped() throws {
        let rotated = try file([picture(width: 3000, height: 2000)], type: .jpeg, properties: [
            kCGImagePropertyOrientation: 6,
            kCGImagePropertyGPSDictionary: [kCGImagePropertyGPSLatitude: 31.2, kCGImagePropertyGPSLatitudeRef: "N"],
            kCGImagePropertyExifDictionary: [kCGImagePropertyExifDateTimeOriginal: "2026:11:29 10:00:00"],
        ])
        let preview = try XCTUnwrap(ImageEncoder.preview(of: rotated))
        XCTAssertTrue((426...427).contains(preview.width))
        XCTAssertEqual(preview.height, 640)
        let properties = try facts(preview.data).properties
        XCTAssertNil(properties[kCGImagePropertyGPSDictionary])
        XCTAssertNil((properties[kCGImagePropertyExifDictionary] as? [CFString: Any])?[kCGImagePropertyExifDateTimeOriginal])
        XCTAssertEqual((properties[kCGImagePropertyOrientation] as? Int) ?? 1, 1)
    }

    func testQualityStepsDownUntilTheJPEGFits() throws {
        let noise = picture(width: 640, height: 640, noise: true)
        let sizes = try [0.8, 0.65, 0.5, 0.35].map { try XCTUnwrap(ImageEncoder.write(noise, quality: $0)).count }
        XCTAssertEqual(sizes, sizes.sorted(by: >))
        let fitted = try XCTUnwrap(ImageEncoder.jpeg(noise, bytes: sizes[2]))
        XCTAssertLessThanOrEqual(fitted.data.count, sizes[2])
        XCTAssertGreaterThan(fitted.data.count, sizes[3])
        XCTAssertNil(ImageEncoder.jpeg(noise, bytes: sizes[3] - 1))
    }

    func testTransparentPixelsBecomeWhite() throws {
        let clear = try file([picture(width: 8, height: 8, alpha: true)], type: .png)
        let preview = try XCTUnwrap(ImageEncoder.preview(of: clear))
        let image = try XCTUnwrap(CGImageSourceCreateWithData(preview.data as CFData, nil).flatMap { CGImageSourceCreateImageAtIndex($0, 0, nil) })
        var pixel = [UInt8](repeating: 0, count: 4)
        let context = try XCTUnwrap(CGContext(data: &pixel, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4,
                                              space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue))
        context.draw(image, in: CGRect(x: 0, y: 0, width: 1, height: 1))
        XCTAssertTrue(pixel.prefix(3).allSatisfy { $0 >= 245 }, "\(pixel)")
    }

    func testAnimatedImagesUploadUnchangedWithAFirstFramePreview() throws {
        let gif = try file([picture(width: 100, height: 80), picture(width: 100, height: 80, noise: true)], type: .gif)
        XCTAssertEqual(ImageEncoder.photoUpload(gif), .original(mediaType: "image/gif", fileExtension: "gif"))
        XCTAssertEqual(ImageEncoder.preview(of: gif).map { [$0.width, $0.height] }, [100, 80])

        let still = try file([picture(width: 3000, height: 2000)], type: .png)
        guard case .sendCopy(let copy)? = ImageEncoder.photoUpload(still) else { return XCTFail("a still photo becomes the send copy") }
        XCTAssertEqual(copy.width, 2048)
        XCTAssertNil(ImageEncoder.photoUpload(Data("not an image".utf8)))
    }

    func testPreviewDecodesAndAMalformedOneNeverDropsTheFile() throws {
        var reducer = UIMessageReducer()
        _ = try reducer.consume(#"{"type":"start","messageId":"assistant-1"}"#)
        for (id, preview) in [("f1", #","preview":{"fileId":"upload_p1","width":640,"height":480}"#),
                              ("f2", #","preview":{"fileId":"upload_p2","width":0,"height":480}"#),
                              ("f3", #","preview":{"fileId":"../p3","width":640,"height":480}"#),
                              ("f4", #","preview":{"fileId":"upload_p4","width":"640","height":480}"#),
                              ("f5", #","preview":{"fileId":"upload_p5","width":641,"height":480}"#),
                              ("f6", "")] {
            try reducer.consume(#"{"type":"data-instant-file","id":"\#(id)","data":{"schemaVersion":1,"fileId":"\#(id)","name":"p.jpg","mediaType":"image/jpeg","sizeBytes":10\#(preview)}}"#)
        }
        XCTAssertEqual(reducer.state.files.map(\.fileId), ["f1", "f2", "f3", "f4", "f5", "f6"])
        XCTAssertEqual(reducer.state.files.map(\.preview), [AttachmentPreview(fileId: "upload_p1", width: 640, height: 480), nil, nil, nil, nil, nil])

        let stored = try JSONDecoder().decode(DeliveredFile.self, from: Data(#"{"fileId":"f","name":"n.png","mediaType":"image/png","sizeBytes":1,"preview":{"fileId":"a/b","width":1,"height":1}}"#.utf8))
        XCTAssertEqual(stored, DeliveredFile(fileId: "f", name: "n.png", mediaType: "image/png", sizeBytes: 1))
        let kept = DeliveredFile(fileId: "upload_a", name: "a.jpg", mediaType: "image/jpeg", sizeBytes: 3, preview: AttachmentPreview(fileId: "upload_b", width: 480, height: 640))
        XCTAssertEqual(try JSONDecoder().decode(DeliveredFile.self, from: JSONEncoder().encode(kept)), kept)

        let uploaded = try JSONDecoder().decode(UploadedAttachment.self, from: Data(#"{"id":"i1","name":"Photo.jpg","mediaType":"image/jpeg","sizeBytes":5,"status":"ready","preview":{"fileId":"upload_p1","width":640,"height":480}}"#.utf8))
        XCTAssertEqual(uploaded.deliveredFile.fileId, "upload_i1")
        XCTAssertEqual(uploaded.deliveredFile.preview, AttachmentPreview(fileId: "upload_p1", width: 640, height: 480))
        let broken = try JSONDecoder().decode(UploadedAttachment.self, from: Data(#"{"id":"i2","name":"a.pdf","mediaType":"application/pdf","sizeBytes":5,"status":"ready","preview":{"fileId":"upload_p2"}}"#.utf8))
        XCTAssertNil(broken.preview)
    }

    func testThumbnailsLoadThePreviewWhenThereIsOne() throws {
        let preview = try XCTUnwrap(AttachmentPreview(fileId: "upload_p", width: 640, height: 480))
        let image = DeliveredFile(fileId: "upload_i", name: "a.jpg", mediaType: "image/jpeg", sizeBytes: 9, preview: preview)
        XCTAssertEqual(image.thumbnailSource, .preview(preview))
        let older = DeliveredFile(fileId: "upload_o", name: "b.jpg", mediaType: "image/jpeg", sizeBytes: 9)
        XCTAssertEqual(older.thumbnailSource, .original(older))
    }

    func testKeptUploadsOpenWithoutADownload() async throws {
        let (client, session) = recordingClient()
        defer { session.invalidateAndCancel() }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let bytes = Data("JPEGBYTES".utf8), previewBytes = Data("SMALL".utf8)
        let file = DeliveredFile(fileId: "upload_i1", name: "Photo 1.jpg", mediaType: "image/jpeg", sizeBytes: bytes.count,
                                 preview: AttachmentPreview(fileId: "upload_p1", width: 640, height: 480))
        try InstantClient.keepDownload(bytes, fileId: file.fileId, name: file.localName, in: directory)
        try InstantClient.keepDownload(previewBytes, fileId: "upload_p1", name: AttachmentPreview.localName, in: directory)

        let original = try await client.downloadFile(file, into: directory)
        XCTAssertEqual(original, InstantClient.downloadLocation(in: directory, fileId: file.fileId, name: file.localName))
        XCTAssertEqual(try Data(contentsOf: original), bytes)
        let shown = try await client.downloadPreview(try XCTUnwrap(file.preview), into: directory)
        XCTAssertEqual(shown, InstantClient.downloadLocation(in: directory, fileId: "upload_p1", name: AttachmentPreview.localName))
        XCTAssertEqual(try Data(contentsOf: shown), previewBytes)
        XCTAssertEqual(PreviewURLProtocol.records.requests(), [])

        XCTAssertThrowsError(try InstantClient.keepDownload(bytes, fileId: "a/b", name: "x.jpg", in: directory))
        XCTAssertThrowsError(try InstantClient.keepDownload(bytes, fileId: "upload_x", name: "../x.jpg", in: directory))
    }

    func testCompleteNamesThePreviewOnlyWhenThereIsOne() async throws {
        let (client, session) = recordingClient()
        defer { session.invalidateAndCancel() }
        let image = try await client.completeAttachment("i1", preview: (id: "p1", width: 640, height: 480))
        XCTAssertEqual(image.preview, AttachmentPreview(fileId: "upload_p1", width: 640, height: 480))
        let plain = try await client.completeAttachment("i2")
        XCTAssertNil(plain.preview)
        let bodies = PreviewURLProtocol.records.requests().map { request in
            (request.path, try? JSONSerialization.jsonObject(with: request.body) as? NSDictionary)
        }
        XCTAssertEqual(bodies.map { $0.0 }, ["/api/v1/attachments/i1/complete", "/api/v1/attachments/i2/complete"])
        XCTAssertEqual(bodies[0].1, ["preview": ["id": "p1", "width": 640, "height": 480]] as NSDictionary)
        XCTAssertEqual(bodies[1].1, [:] as NSDictionary)
    }

    private func recordingClient() -> (InstantClient, URLSession) {
        PreviewURLProtocol.records.reset()
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [PreviewURLProtocol.self]
        let session = URLSession(configuration: configuration)
        return (InstantClient(baseURL: URL(string: "http://instant-previews.test")!, bearerToken: "preview-test", session: session), session)
    }

    private func picture(width: Int, height: Int, alpha: Bool = false, noise: Bool = false) -> CGImage {
        let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                                space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                bitmapInfo: (alpha ? CGImageAlphaInfo.premultipliedLast : CGImageAlphaInfo.noneSkipLast).rawValue)!
        if noise, let pixels = context.data?.bindMemory(to: UInt8.self, capacity: width * height * 4) {
            var seed: UInt32 = 7
            for index in 0..<(width * height * 4) {
                seed = seed &* 1_664_525 &+ 1_013_904_223
                pixels[index] = UInt8(truncatingIfNeeded: seed >> 24)
            }
        } else if alpha {
            context.clear(CGRect(x: 0, y: 0, width: width, height: height))
        } else {
            context.setFillColor(red: 0.2, green: 0.6, blue: 0.3, alpha: 1)
            context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        }
        return context.makeImage()!
    }

    private func file(_ images: [CGImage], type: UTType, properties: [CFString: Any] = [:]) throws -> Data {
        let data = NSMutableData()
        let destination = try XCTUnwrap(CGImageDestinationCreateWithData(data, type.identifier as CFString, images.count, nil))
        for image in images { CGImageDestinationAddImage(destination, image, properties as CFDictionary) }
        XCTAssertTrue(CGImageDestinationFinalize(destination))
        return data as Data
    }

    private func facts(_ data: Data) throws -> (type: String?, size: [Int], properties: [CFString: Any]) {
        let source = try XCTUnwrap(CGImageSourceCreateWithData(data as CFData, nil))
        let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any] ?? [:]
        return (CGImageSourceGetType(source) as String?, [properties[kCGImagePropertyPixelWidth] as? Int ?? 0, properties[kCGImagePropertyPixelHeight] as? Int ?? 0], properties)
    }
}

private final class PreviewURLProtocol: URLProtocol, @unchecked Sendable {
    struct Request: Equatable { let path: String; let body: Data }
    final class Records: @unchecked Sendable {
        private let lock = NSLock()
        private var seen: [Request] = []
        func reset() { lock.withLock { seen = [] } }
        func append(_ request: Request) { lock.withLock { seen.append(request) } }
        func requests() -> [Request] { lock.withLock { seen } }
    }
    static let records = Records()

    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "instant-previews.test" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        guard let url = request.url else { return client!.urlProtocol(self, didFailWithError: InstantClientError.invalidResponse) }
        Self.records.append(Request(path: url.path, body: Self.body(request)))
        let id = url.pathComponents.dropLast().last ?? ""
        guard request.httpMethod == "POST", url.path.hasSuffix("/complete") else {
            return client!.urlProtocol(self, didFailWithError: InstantClientError.invalidResponse)
        }
        let preview = id == "i1" ? #","preview":{"fileId":"upload_p1","width":640,"height":480}"# : ""
        let body = Data(#"{"id":"\#(id)","name":"Photo.jpg","mediaType":"image/jpeg","sizeBytes":5,"status":"ready"\#(preview)}"#.utf8)
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!,
                            cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: body)
        client?.urlProtocolDidFinishLoading(self)
    }

    private static func body(_ request: URLRequest) -> Data {
        if let data = request.httpBody { return data }
        guard let stream = request.httpBodyStream else { return Data() }
        stream.open(); defer { stream.close() }
        var result = Data(); var bytes = [UInt8](repeating: 0, count: 4096)
        while true {
            let count = stream.read(&bytes, maxLength: bytes.count)
            if count <= 0 { break }
            result.append(contentsOf: bytes.prefix(count))
        }
        return result
    }
}
