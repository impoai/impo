import XCTest
@testable import InstantClient

/// contracts/photo-life.md: the wire shapes, and the sensitive lists every side holds (contracts/fixtures/photo-life-sensitive.json).
final class PhotoLifeTests: XCTestCase {
    func testTheSensitiveListsAndCasesAreTheServers() throws {
        struct Fixture: Decodable { struct Case: Decodable { let text: String; let sensitive: Bool }; let prefixes: [String]; let words: [String]; let cases: [Case] }
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../../../../../contracts/fixtures/photo-life-sensitive.json").standardizedFileURL
        let fixture = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: url))
        XCTAssertEqual(PhotoLifeSensitive.prefixes, fixture.prefixes)
        XCTAssertEqual(PhotoLifeSensitive.words, Set(fixture.words))
        for example in fixture.cases { XCTAssertEqual(PhotoLifeSensitive.matches(example.text), example.sensitive, example.text) }
    }

    func testTheViewDecodesNullFieldsAsAbsentAndTombstonesWithoutEvidence() throws {
        let json = """
        {"sources":[{"id":"S1","deviceId":"D1","contributorUserId":"U1","status":"open","epoch":3,"sequence":7,"revision":"r","analysisVersion":"v","syncedAt":"2026-11-15T01:00:00.000Z",
          "coverage":{"indexed":1840,"total":5400,"photos":1500,"videos":120,"screenshots":220,"oldest":"2024-08-01","newest":"2026-11-14","scope":"recent","access":"limited","people":false,"places":false,"complete":false}},
          {"id":"S0","deviceId":"D0","contributorUserId":"U1","status":"withdrawn","epoch":4,"sequence":9,"revision":null,"analysisVersion":null,"coverage":null,"syncedAt":null}],
         "profile":{"status":"ready","stale":true,"generatedAt":"2026-11-15T01:01:00.000Z","basis":[{"sourceId":"S1","epoch":3,"revision":"r"}],
          "summary":{"text":"Tennis and Tokyo.","evidence":[{"source":"S1","item":"city:tokyo|jp","hash":"0000000000000001"}]},
          "fields":{"home":null,"places":null,"travel":[{"text":"Nine days in Tokyo.","evidence":[{"source":"S1","item":"city:tokyo|jp","hash":"0000000000000001"}]}],"interests":null,"food":null,"routines":null,"pets":null,"social":null,"recent":null},"hidden":2},
         "evidence":{"S1":{"city:tokyo|jp":{"kind":"place","title":"Tokyo, JP","text":"Tokyo, JP: 212 photos on 9 days","photos":212,"hash":"0000000000000001"}}}}
        """
        let view = try JSONDecoder().decode(PhotoLife.self, from: Data(json.utf8))
        XCTAssertEqual(view.sources.map(\.isOpen), [true, false])
        XCTAssertEqual(view.source(device: "d1")?.epoch, 3)
        XCTAssertNil(view.sources[1].coverage)
        XCTAssertEqual(Array(view.profile.fields.keys), ["travel"], "a null field is absent")
        XCTAssertEqual(view.profile.hidden, 2)
        XCTAssertTrue(view.profile.stale && view.profile.hasContent && !view.profile.isWriting)
        XCTAssertEqual(view.evidence["S1"]?["city:tokyo|jp"]?.photos, 212)
        XCTAssertEqual(try JSONDecoder().decode(PhotoLife.self, from: Data("{}".utf8)), PhotoLife())
    }

    func testEvidenceIsTheSameBytesForTheSameContentAndCarriesNothingElse() throws {
        let coverage = PhotoLife.Coverage(indexed: 10, total: nil, photos: 9, videos: 1, screenshots: 0, oldest: "2026-01-01", newest: "2026-02-01", scope: "all", access: "full", people: false, places: false, complete: true)
        let items = [PhotoLifeEvidence.Item(id: "city:tokyo|jp", kind: "place", title: "Tokyo, JP", text: "Tokyo, JP: 2 photos on 1 day", photos: 2, hash: "00000000000000aa")]
        let first = PhotoLifeEvidence.canonical(analysisVersion: "v1", coverage: coverage, items: items)
        XCTAssertEqual(first, PhotoLifeEvidence.canonical(analysisVersion: "v1", coverage: coverage, items: items))
        XCTAssertNotEqual(first, PhotoLifeEvidence.canonical(analysisVersion: "v2", coverage: coverage, items: items))
        let body = try JSONSerialization.jsonObject(with: PhotoLifeEvidence.encoder.encode(PhotoLifeEvidence(epoch: 1, sequence: 2, revision: String(repeating: "a", count: 64), analysisVersion: "v1", coverage: coverage, items: items))) as! [String: Any]
        XCTAssertEqual(Set(body.keys), ["epoch", "sequence", "revision", "schemaVersion", "analysisVersion", "coverage", "items"])
        XCTAssertEqual(Set((body["items"] as! [[String: Any]])[0].keys), ["id", "kind", "title", "text", "photos", "hash"])
        XCTAssertNil((body["coverage"] as! [String: Any])["total"], "an unknown total is left out")
    }
}
