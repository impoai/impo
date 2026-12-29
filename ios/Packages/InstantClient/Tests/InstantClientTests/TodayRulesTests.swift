import Foundation
import XCTest
@testable import InstantClient

final class TodayRulesTests: XCTestCase {
    /// A brief whose cards are app items with a checkbox, `items` as (id, completed, revision), then a plain card "n1".
    private func brief(_ id: String, items: [(String, Bool, Int)]) throws -> TodayBrief {
        let rows = items.map { #"{"id":"\#($0.0)","intent":"reply","type":"suggestion","style":"plan","eyebrow":"","title":"\#($0.0)","body":"","bullets":[],"sourceIds":[],"links":[],"completed":\#($0.1),"revision":\#($0.2)}"# }
        let note = #"{"id":"n1","type":"note","style":"plan","eyebrow":"","title":"Note","body":"","bullets":[],"sourceIds":[],"links":[]}"#
        let json = #"{"id":"\#(id)","localDate":"2026-10-26","timeZone":"UTC","kind":"post-x","label":"Post","scheduledAt":"2026-10-26T08:00:00Z","createdAt":"2026-10-26T08:00:00Z","status":"completed","inputTruncated":false,"sources":[],"content":{"cards":[\#((rows + [note]).joined(separator: ","))]}}"#
        return try JSONDecoder().decode(TodayBrief.self, from: Data(json.utf8))
    }
    private func items(_ brief: TodayBrief?) -> [String: (Bool?, Int?)] {
        Dictionary(uniqueKeysWithValues: (brief?.content?.cards ?? []).filter { $0.intent != nil }.map { ($0.id!, ($0.completed, $0.revision)) })
    }

    func testAStaleListKeepsATickThatLandedAfterItWasRead() throws {
        let known = try brief("b1", items: [("i1", true, 4), ("i2", false, 1)])
        let stale = try brief("b1", items: [("i1", false, 3), ("i2", true, 2)])
        let merged = TodayRules.merge([stale], known: [known], removed: TodayRemovals())
        XCTAssertEqual(items(merged.first)["i1"]?.0, true, "the tick stays")
        XCTAssertEqual(items(merged.first)["i1"]?.1, 4, "the next tap sends the known revision, not the stale one")
        XCTAssertEqual(items(merged.first)["i2"]?.0, true, "a higher revision from the server wins")
        XCTAssertEqual(items(merged.first)["i2"]?.1, 2)
    }

    func testStarredDecodesAndDefaultsToAbsent() throws {
        let plain = try brief("b1", items: [])
        XCTAssertNil(plain.content?.cards.last?.starred, "older answers have no starred field")
        let card = #"{"id":"n1","type":"note","style":"plan","eyebrow":"","title":"Note","body":"","bullets":[],"sourceIds":[],"links":[],"starred":true}"#
        XCTAssertEqual(try JSONDecoder().decode(TodayCard.self, from: Data(card.utf8)).starred, true)
    }

    func testCardMediaDecodesLenientlyAndIsEmptyWhenAbsent() throws {
        func card(_ media: String?) throws -> TodayCard {
            let field = media.map { #","media":\#($0)"# } ?? ""
            let json = #"{"id":"m1","kind":"update","type":"recap","style":"reflection","eyebrow":"Ukiyo-e woodblock","title":"A day in blue","body":"How it was made.","bullets":[],"sourceIds":[],"links":[]\#(field)}"#
            return try JSONDecoder().decode(TodayCard.self, from: Data(json.utf8))
        }
        XCTAssertEqual(try card(nil).media, [], "older servers send no media")
        XCTAssertEqual(try card("null").media, [])
        XCTAssertEqual(try card(#"{"fileId":"x"}"#).media, [], "a value that is not a list does not fail the card")
        let picture = try card(#"[{"fileId":"0b9f2f5e-6c1d-4a4e-9a51-5d2b6c7e8f90_med_0123456789abcdef0123456789abcdef","mediaType":"image/png","alt":"A harbour at dusk","width":1024,"height":1280,"sizeBytes":245760}]"#)
        XCTAssertEqual(picture.media, [TodayMedia(fileId: "0b9f2f5e-6c1d-4a4e-9a51-5d2b6c7e8f90_med_0123456789abcdef0123456789abcdef", mediaType: "image/png", alt: "A harbour at dusk", width: 1024, height: 1280, sizeBytes: 245760)])
        XCTAssertEqual(try XCTUnwrap(picture.media.first?.aspectRatio), 0.8, accuracy: 0.0001)
        XCTAssertEqual(picture.media.first?.fileName, "Impo Moments.png")
        let mixed = try card(#"[{"fileId":"a","mediaType":"image/jpeg"},{"fileId":"../b","mediaType":"image/png","alt":""},{"fileId":"c","mediaType":"video/mp4","alt":""},7,{"fileId":"d","mediaType":"image/webp","alt":"d","width":"wide","height":-3,"sizeBytes":"big"},{"fileId":"e","mediaType":"image/png","alt":"e","sizeBytes":0},{"fileId":"f","mediaType":"image/png","alt":"f","sizeBytes":12.5},{"fileId":"g","mediaType":"image/png","alt":"g"}]"#)
        XCTAssertEqual(mixed.media.map(\.fileId), ["a", "d", "e", "f", "g"], "paths, non-images and non-objects are dropped")
        XCTAssertEqual(mixed.media.first?.alt, "", "a missing alt is empty")
        XCTAssertNil(mixed.media[1].aspectRatio, "an invalid size is unknown")
        XCTAssertEqual(mixed.media.map(\.sizeBytes), [nil, nil, nil, nil, nil], "a missing, non-integer or zero sizeBytes is unknown")
        let pictures = (0..<10).map { #"{"fileId":"photo\#($0)","mediaType":"image/png","alt":""}"# }
        let gallery = try card("[" + (Array(pictures.prefix(1)) + pictures).joined(separator: ",") + "]")
        XCTAssertEqual(gallery.media.map(\.fileId), (0..<9).map { "photo\($0)" })
        XCTAssertNil(TodayMedia(fileId: "x", mediaType: "image/png", alt: "", sizeBytes: 104_857_601).sizeBytes, "over 100 MB is not taken as a size")
        let encoded = try JSONEncoder().encode(picture)
        XCTAssertEqual(try JSONDecoder().decode(TodayCard.self, from: encoded), picture, "a stored card keeps its picture")
        XCTAssertEqual(try JSONDecoder().decode(TodayCard.self, from: JSONEncoder().encode(try card(nil))).media, [])
    }

    func testBriefReadsAskForCardVersionSix() {
        XCTAssertEqual(InstantClient.todayCardVersion, "6")
    }

    func testANewBriefIsTakenAsIs() throws {
        let fresh = try brief("b2", items: [("i1", false, 1)])
        XCTAssertEqual(TodayRules.merge([fresh], known: [], removed: TodayRemovals()), [fresh])
        XCTAssertEqual(TodayRules.merge(fresh, known: nil, removed: TodayRemovals()), fresh)
    }

    func testRemovedBriefsAndHiddenCardsStayGone() throws {
        var removed = TodayRemovals()
        removed.briefs.insert("b1")
        removed.removeCard("n1", of: "b2")
        let merged = TodayRules.merge([try brief("b1", items: []), try brief("b2", items: [("i1", false, 0)]), try brief("b3", items: [("i1", false, 0)])], known: [], removed: removed)
        XCTAssertEqual(merged.map(\.id), ["b2", "b3"], "a deleted brief does not come back")
        XCTAssertEqual(merged[0].content?.cards.map(\.id), ["i1"], "the hidden card does not come back")
        XCTAssertEqual(merged[1].content?.cards.map(\.id), ["i1", "n1"], "the same card id in another brief stays")
        XCTAssertTrue(removed.hidesCard("n1", of: "b2"))
        XCTAssertFalse(removed.hidesCard("n1", of: "b3"))
    }
}
