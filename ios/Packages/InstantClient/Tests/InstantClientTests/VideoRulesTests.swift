import Foundation
import XCTest
@testable import InstantClient

final class VideoRulesTests: XCTestCase {
    func testUprightSizeFollowsTheTrackTransform() {
        typealias Size = VideoSendRules.Size
        XCTAssertEqual(VideoSendRules.upright(width: 1920, height: 1080, a: 1, b: 0, c: 0, d: 1), Size(width: 1920, height: 1080))
        XCTAssertEqual(VideoSendRules.upright(width: 1920, height: 1080, a: 0, b: 1, c: -1, d: 0), Size(width: 1080, height: 1920), "portrait, a quarter turn")
        XCTAssertEqual(VideoSendRules.upright(width: 1920, height: 1080, a: 0, b: -1, c: 1, d: 0), Size(width: 1080, height: 1920), "three quarter turns")
        XCTAssertEqual(VideoSendRules.upright(width: 1920, height: 1080, a: -1, b: 0, c: 0, d: -1), Size(width: 1920, height: 1080), "upside down")
    }

    func testTargetSizeCapsTheLongSideNeverEnlargesAndStaysEven() {
        typealias Size = VideoSendRules.Size
        XCTAssertEqual(VideoSendRules.target(Size(width: 1920, height: 1080)), Size(width: 1280, height: 720))
        XCTAssertEqual(VideoSendRules.target(Size(width: 1080, height: 1920)), Size(width: 720, height: 1280))
        XCTAssertEqual(VideoSendRules.target(Size(width: 3840, height: 2160)), Size(width: 1280, height: 720))
        XCTAssertEqual(VideoSendRules.target(Size(width: 4032, height: 3024)), Size(width: 1280, height: 960))
        XCTAssertEqual(VideoSendRules.target(Size(width: 1280, height: 720)), Size(width: 1280, height: 720))
        XCTAssertEqual(VideoSendRules.target(Size(width: 640, height: 360)), Size(width: 640, height: 360), "never enlarged")
        XCTAssertEqual(VideoSendRules.target(Size(width: 721, height: 405)), Size(width: 720, height: 404), "odd sides round down to even")
        XCTAssertEqual(VideoSendRules.target(Size(width: 2560, height: 1)), Size(width: 1280, height: 2))
        let wide = VideoSendRules.target(Size(width: 1920, height: 1280))
        XCTAssertEqual(wide.width, 1280)
        XCTAssertEqual(wide.height, 852)
    }

    func testBitrateIsTwoMegabitsOrTheSourcesWhenLower() {
        XCTAssertEqual(VideoSendRules.videoBitrate(source: 16_000_000), 2_000_000)
        XCTAssertEqual(VideoSendRules.videoBitrate(source: 1_200_000), 1_200_000)
        XCTAssertEqual(VideoSendRules.videoBitrate(source: 10_000), VideoSendRules.minimumVideoBitrate)
        XCTAssertEqual(VideoSendRules.videoBitrate(source: nil), 2_000_000)
        XCTAssertEqual(VideoSendRules.videoBitrate(source: 0), 2_000_000)
        XCTAssertEqual(VideoSendRules.videoBitrate(source: .nan), 2_000_000)
        XCTAssertEqual(VideoSendRules.audioBitrate, 128_000)
    }

    func testFrameRateIsAtMostThirty() {
        XCTAssertEqual(VideoSendRules.frameRate(source: 60), 30)
        XCTAssertEqual(VideoSendRules.frameRate(source: 240), 30)
        XCTAssertEqual(VideoSendRules.frameRate(source: 29.97), 30)
        XCTAssertEqual(VideoSendRules.frameRate(source: 23.976), 24)
        XCTAssertEqual(VideoSendRules.frameRate(source: 0), 30)
        XCTAssertEqual(VideoSendRules.frameRate(source: .infinity), 30)
    }

    func testOnlyTheSizeOfAVideoLimitsIt() {
        XCTAssertEqual(VideoSendRules.maxUploadBytes(mediaType: "video/mp4"), 209_715_200)
        XCTAssertEqual(VideoSendRules.maxUploadBytes(mediaType: "Video/QuickTime; codecs=hvc1"), 209_715_200)
        XCTAssertEqual(VideoSendRules.maxUploadBytes(mediaType: "image/jpeg"), 209_715_200)
        XCTAssertEqual(VideoSendRules.maxUploadBytes(mediaType: "application/octet-stream"), 209_715_200)
    }

    func testASizeOverTheLimitNeverReadsAsTheLimit() {
        XCTAssertEqual(VideoSendRules.megabytes(209_715_200), 200)
        XCTAssertEqual(VideoSendRules.megabytes(209_715_201), 200.1)
        XCTAssertEqual(VideoSendRules.megabytes(262_144_000), 250)
        XCTAssertEqual(VideoSendRules.expectedBytes(written: 210_000_000, fraction: 0.5), 420_000_000)
        XCTAssertEqual(VideoSendRules.expectedBytes(written: 210_000_000, fraction: 0), 210_000_000)
        XCTAssertEqual(VideoSendRules.expectedBytes(written: 210_000_000, fraction: 1), 210_000_000)
    }

    func testDurationLabels() {
        XCTAssertEqual(VideoSendRules.durationLabel(milliseconds: 0), "0:00")
        XCTAssertEqual(VideoSendRules.durationLabel(milliseconds: 300), "0:01", "any video shows at least a second")
        XCTAssertEqual(VideoSendRules.durationLabel(milliseconds: 7_400), "0:07")
        XCTAssertEqual(VideoSendRules.durationLabel(milliseconds: 7_500), "0:08")
        XCTAssertEqual(VideoSendRules.durationLabel(milliseconds: 65_000), "1:05")
        XCTAssertEqual(VideoSendRules.durationLabel(milliseconds: 300_000), "5:00")
        XCTAssertEqual(VideoSendRules.durationLabel(milliseconds: 754_000), "12:34")
        XCTAssertEqual(VideoSendRules.durationLabel(milliseconds: 3_723_000), "1:02:03")
    }

    func testFileNameIsVideoAndEightHexDigits() {
        XCTAssertEqual(VideoSendRules.fileName(random: "1A2B3C4D-0000-4000-8000-000000000000"), "Video-1A2B3C4D.mp4")
        XCTAssertNotNil(VideoSendRules.fileName().range(of: "^Video-[0-9A-F]{8}\\.mp4$", options: .regularExpression))
    }

    func testEveryVideoFileIsAVideoWithOrWithoutItsDescription() throws {
        var reducer = UIMessageReducer()
        _ = try reducer.consume(#"{"type":"start","messageId":"assistant-1"}"#)
        let poster = #""preview":{"fileId":"upload_p1","width":360,"height":640}"#
        for (id, extra) in [("v1", #","video":{"durationMs":61250,"width":720,"height":1280}"#),
                            ("v2", #","video":{"durationMs":0,"width":720,"height":1280}"#),
                            ("v3", #","video":{"durationMs":"61250","width":720,"height":1280}"#),
                            ("v4", #","video":{"durationMs":1000,"width":16385,"height":1280}"#),
                            ("v5", "")] {
            _ = try reducer.consume(#"{"type":"data-instant-file","id":"\#(id)","data":{"schemaVersion":1,"fileId":"\#(id)","name":"Video-1.mp4","mediaType":"video/mp4","sizeBytes":40000000,\#(poster)\#(extra)}}"#)
        }
        let files = reducer.state.files
        XCTAssertEqual(files.map(\.fileId), ["v1", "v2", "v3", "v4", "v5"], "a malformed description never drops the file")
        XCTAssertEqual(files[0].video, AttachmentVideo(durationMs: 61_250, width: 720, height: 1280))
        XCTAssertEqual(files.map(\.isVideo), [true, true, true, true, true])
        XCTAssertEqual(files[0].preview?.fileId, "upload_p1")

        let described = AttachmentVideo(durationMs: 1_000, width: 10, height: 10)
        for (name, type, expected) in [
            ("clip.mp4", "application/octet-stream", true), ("clip.M4V", "", true), ("clip.webm", "application/octet-stream", true),
            ("clip", "video/mp4", true), ("clip.avi", "video/x-msvideo", true), ("clip.mp4", "application/pdf", false),
            ("clip", "application/octet-stream", false), ("index.ts", "video/mp2t", false), ("notes.txt", "text/plain", false),
        ] {
            XCTAssertEqual(DeliveredFile(fileId: "f", name: name, mediaType: type, sizeBytes: 1).isVideo, expected, "\(name) \(type)")
        }
        XCTAssertTrue(DeliveredFile(fileId: "f", name: "clip.mov", mediaType: "Video/QuickTime", sizeBytes: 1, video: described).isVideo)
    }

    func testStoredFilesKeepTheDescription() throws {
        let file = DeliveredFile(fileId: "upload_v", name: "Video-1.mp4", mediaType: "video/mp4", sizeBytes: 3,
                                 preview: AttachmentPreview(fileId: "upload_p", width: 360, height: 640),
                                 video: AttachmentVideo(durationMs: 4_000, width: 720, height: 1280))
        XCTAssertEqual(try JSONDecoder().decode(DeliveredFile.self, from: JSONEncoder().encode(file)), file)
        let malformed = Data(#"{"fileId":"upload_v","name":"a.mp4","mediaType":"video/mp4","sizeBytes":3,"video":{"durationMs":-1,"width":1,"height":1}}"#.utf8)
        let decoded = try JSONDecoder().decode(DeliveredFile.self, from: malformed)
        XCTAssertNil(decoded.video)
        XCTAssertTrue(decoded.isVideo)
    }

    func testTheCompleteAnswerCarriesTheDescriptionToTheDeliveredFile() throws {
        let json = #"{"id":"0f8fad5b-d9cb-469f-a165-70867728950e","name":"Video-1.mp4","mediaType":"video/mp4","sizeBytes":3,"status":"ready","preview":{"fileId":"upload_p","width":360,"height":640},"video":{"durationMs":4000,"width":720,"height":1280}}"#
        let uploaded = try JSONDecoder().decode(UploadedAttachment.self, from: Data(json.utf8))
        XCTAssertEqual(uploaded.video, AttachmentVideo(durationMs: 4_000, width: 720, height: 1280))
        XCTAssertTrue(uploaded.deliveredFile.isVideo)
        XCTAssertEqual(uploaded.deliveredFile.fileId, "upload_0f8fad5b-d9cb-469f-a165-70867728950e")
    }

    func testAStreamLinkIsHTTPSAndFreshUntilAMinuteBeforeItExpires() throws {
        let link = try JSONDecoder().decode(VideoStreamLink.self, from: Data(#"{"url":"https://r2.example/clip?sig=1","expiresAt":"2026-12-12T10:00:00.000Z"}"#.utf8))
        XCTAssertEqual(link.url.absoluteString, "https://r2.example/clip?sig=1")
        let expiry = try XCTUnwrap(ReadStateRules.date("2026-12-12T10:00:00.000Z"))
        XCTAssertEqual(link.expiresAt, expiry)
        XCTAssertTrue(link.isFresh(at: expiry.addingTimeInterval(-61)))
        XCTAssertFalse(link.isFresh(at: expiry.addingTimeInterval(-59)))
        XCTAssertFalse(link.isFresh(at: expiry.addingTimeInterval(10)))
        for bad in [#"{"url":"http://r2.example/clip","expiresAt":"2026-12-12T10:00:00.000Z"}"#, #"{"url":"https://r2.example/clip","expiresAt":"soon"}"#] {
            XCTAssertThrowsError(try JSONDecoder().decode(VideoStreamLink.self, from: Data(bad.utf8)), bad)
        }
    }
}
