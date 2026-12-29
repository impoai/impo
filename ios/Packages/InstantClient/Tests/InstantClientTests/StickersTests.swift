import XCTest
@testable import InstantClient

final class StickersTests: XCTestCase {
    private let payload = Data(#"{"v":"5.7.4","fr":60,"w":512,"h":512,"layers":[]}"#.utf8)
    private let plain = Data(base64Encoded: "H4sIAAAAAAAC/6tWKlOyUjLVM9czUdJRSitSsjIz0FEqV7IyNTTSUcqA0jmJlalFxUpW0bG1AP+IRlYxAAAA")!
    private let named = Data(base64Encoded: "H4sICAAAAAAC/3guanNvbgCrVipTslIy1TPXM1HSUUorUrIyM9BRKleyMjU00lHKgNI5iZWpRcVKVtGxtQD/iEZWMQAAAA==")!

    func testTGSFilesUnzipToTheirLottieJSON() throws {
        XCTAssertEqual(try StickerRules.lottieJSON(tgs: plain), payload)
        XCTAssertEqual(try StickerRules.lottieJSON(tgs: named), payload)
        XCTAssertThrowsError(try StickerRules.lottieJSON(tgs: payload)) { XCTAssertEqual($0 as? StickerRules.FileError, .notGzip) }
        var cut = plain
        cut.removeLast(12)
        XCTAssertThrowsError(try StickerRules.lottieJSON(tgs: cut))
        var wrongSize = plain
        wrongSize[wrongSize.count - 4] ^= 0x01
        XCTAssertThrowsError(try StickerRules.lottieJSON(tgs: wrongSize)) { XCTAssertEqual($0 as? StickerRules.FileError, .damaged) }
    }

    func testAKeptFileMustMatchItsCatalogHash() {
        let sticker = StickerCatalog.Sticker(id: "noto/1f600", emoji: "😀", name: "smile", format: "tgs", file: "noto/1f600.tgs",
                                             sha256: "583D22106EB12F66592DF12756EC261C09FE24169E02D6267114A57BF04E9B37", bytes: plain.count)
        XCTAssertTrue(StickerRules.matches(plain, sticker))
        XCTAssertFalse(StickerRules.matches(named, sticker))
    }

    func testCatalogDecodesIndexesAndPointsAtHTTPSFiles() throws {
        let json = #"{"version":1,"base":"https://impo.ai/stickers/v1/","credit":"Animated emoji: Noto","source":"https://x","packs":[{"id":"noto-smileys","title":"Smileys","stickers":[{"id":"noto/1f600","emoji":"😀","name":"smile","format":"tgs","file":"noto/1f600.tgs","sha256":"aa","bytes":3},{"id":"noto/1f601","emoji":"😁","name":"grin","format":"tgs","file":"http://evil.test/x.tgs","sha256":"bb","bytes":4}]}]}"#
        let catalog = try JSONDecoder().decode(StickerCatalog.self, from: Data(json.utf8))
        let index = catalog.index()
        XCTAssertEqual(index["noto/1f600"]?.emoji, "😀")
        XCTAssertEqual(catalog.url(index["noto/1f600"]!)?.absoluteString, "https://impo.ai/stickers/v1/noto/1f600.tgs")
        XCTAssertNil(catalog.url(index["noto/1f601"]!))
    }

    func testRecentKeepsTheNewestFirstOnceAndAtMostTwenty() {
        var recent: [String] = []
        for number in 1...25 { recent = StickerRules.recent(recent, sending: "s\(number)") }
        XCTAssertEqual(recent.count, StickerRules.recentLimit)
        XCTAssertEqual(recent.first, "s25")
        recent = StickerRules.recent(recent, sending: "s10")
        XCTAssertEqual(Array(recent.prefix(2)), ["s10", "s25"])
        XCTAssertEqual(recent.filter { $0 == "s10" }.count, 1)
        let index = ["s10": StickerCatalog.Sticker(id: "s10", emoji: "x", name: "", format: "tgs", file: "f", sha256: "", bytes: 0)]
        XCTAssertEqual(StickerRules.shownRecent(recent, index: index).map(\.id), ["s10"])
    }

    func testHistoryCarriesAMembersStickerAndTheSendBodyHasNoText() throws {
        let json = #"{"id":"m1","role":"user","sequence":3,"text":"😀","status":"completed","parts":[{"type":"text","text":"😀"}],"sticker":"noto/1f600"}"#
        let message = try JSONDecoder().decode(ConversationMessage.self, from: Data(json.utf8))
        XCTAssertEqual(message.sticker, "noto/1f600")
        XCTAssertEqual(StoreMessage(message).sticker, "noto/1f600")
        let reply = #"{"id":"m2","role":"assistant","sequence":4,"text":"hi","status":"completed","sticker":"noto/1f600"}"#
        XCTAssertNil(try JSONDecoder().decode(ConversationMessage.self, from: Data(reply.utf8)).sticker)
    }

    func testMadeStickerIdsAndReplyLinks() throws {
        let id = "made/0123456789abcdef01234567"
        XCTAssertTrue(StickerRules.isMade(id))
        XCTAssertFalse(StickerRules.isMade("made/0123456789ABCDEF01234567"))
        XCTAssertFalse(StickerRules.isMade("impo/hello"))
        XCTAssertEqual(StickerRules.linkedSticker("ai.impo://sticker/" + id), id)
        XCTAssertNil(StickerRules.linkedSticker("ai.impo://sticker/noto/1f600"))
        XCTAssertNil(StickerRules.linkedSticker("ai.impo://photos/" + id))
        let made = try JSONDecoder().decode(MadeSticker.self, from: Data(#"{"id":"\#(id)","emoji":"😺","title":"Boba cat","sha256":"aa","bytes":3,"createdAt":"2026-12-03T00:00:00.000Z"}"#.utf8))
        XCTAssertEqual(made.sticker, StickerCatalog.Sticker(id: id, emoji: "😺", name: "Boba cat", format: "tgs", file: id, sha256: "aa", bytes: 3))
        XCTAssertTrue(StickerRules.matches(plain, StickerCatalog.Sticker(id: id, emoji: "", name: "", format: "tgs", file: id, sha256: StickerRules.sha256(plain), bytes: plain.count)))
    }
}
