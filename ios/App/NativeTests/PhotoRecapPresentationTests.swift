import Foundation
import InstantClient
import PhotoIntelligence
import XCTest
#if DEBUG
import SwiftUI
import UIKit
#endif
@testable import Instant

final class PhotoRecapPresentationTests: XCTestCase {
    #if DEBUG
    @MainActor func testDebugThumbnailSourceIsExplicitAndUsesOnlyInMemoryImages() {
        var environment = EnvironmentValues()
        XCTAssertNil(environment.photoRecapFixturePhotos)
        XCTAssertNil(environment.photoRecapFixtureSection)
        let image = UIGraphicsImageRenderer(size: CGSize(width: 2, height: 2)).image { context in
            UIColor.blue.setFill(); context.fill(CGRect(x: 0, y: 0, width: 2, height: 2))
        }
        let id = PhotoRecapFixturePhotos.id("ramen")
        let source = PhotoRecapFixturePhotos(images: [id: image])
        environment.photoRecapFixturePhotos = source
        XCTAssertEqual(environment.photoRecapFixturePhotos?.ids, [id])
        XCTAssertEqual(source.readable(["not-a-fixture", id, id]), [id])
        XCTAssertTrue(source.images[id] === image)
        XCTAssertNil(source.images["not-a-fixture"])
    }
    #endif

    func testGridAtBoundaryAndOverflowIncludesReplacedPhoto() {
        let ids = (1...20).map(String.init)
        XCTAssertEqual(PhotoRecapPresentation.grid(ids: Array(ids.prefix(8)), total: 8), .init(photos: Array(ids.prefix(8)), remaining: 0, rows: 2))
        XCTAssertEqual(PhotoRecapPresentation.grid(ids: ids, total: 20), .init(photos: Array(ids.prefix(7)), remaining: 13, rows: 2))
        XCTAssertEqual(PhotoRecapPresentation.grid(ids: ["a", "a", "", "b"], total: 2), .init(photos: ["a", "b"], remaining: 0, rows: 1))
        XCTAssertEqual(PhotoRecapPresentation.grid(ids: [], total: 0), .init(photos: [], remaining: 0, rows: 0))
        XCTAssertEqual(PhotoRecapPresentation.grid(ids: ["a"], total: 200).remaining, 199)
        XCTAssertEqual(PhotoRecapPresentation.grid(ids: ids, total: 20, columns: 2).photos.count, 3)
        XCTAssertEqual(PhotoRecapPresentation.grid(ids: ids, total: 20, columns: 2).remaining, 17)
    }

    private func group(_ id: String, kind: String, title: String, last: String? = nil) throws -> LifeGroup {
        let json: [String: Any] = ["id": id, "kind": kind, "title": title, "photoCount": 10, "dayCount": 2,
            "lastDay": last as Any? ?? NSNull(), "facts": [:], "sampleAssetIDs": ["a", "b"], "membersFingerprint": "f"]
        return try JSONDecoder().decode(LifeGroup.self, from: JSONSerialization.data(withJSONObject: json))
    }

    func testYearRowsOnlyUseIndexedGroupsAndNewestFirst() throws {
        let groups = try [group("year:2024", kind: "year", title: "2024"), group("food", kind: "food", title: "Food"), group("year:2026", kind: "year", title: "2026")]
        XCTAssertEqual(PhotoRecapPresentation.years(groups).map(\.title), ["2026", "2024"])
        XCTAssertEqual(PhotoRecapPresentation.years(groups)[0].sampleAssetIDs, ["a", "b"])
    }

    func testTripsAreNewestFirstWithStableTies() throws {
        let groups = try [group("trip:a", kind: "trip", title: "A", last: "2024-05-12"), group("city", kind: "city", title: "City"), group("trip:b", kind: "trip", title: "B", last: "2026-03-19")]
        XCTAssertEqual(PhotoRecapPresentation.trips(groups).map(\.id), ["trip:b", "trip:a"])
    }

    func testStatementThumbnailsAreDistinctLocalEvidenceInEvidenceOrder() {
        XCTAssertEqual(PhotoRecapPresentation.statementPhotos(["", "a", "a", "b", "c"]), ["a", "b"])
        XCTAssertEqual(PhotoRecapPresentation.statementPhotos([]), [])
        let summary = PhotoLife.Statement(text: "Summary", evidence: [])
        let rows = (0..<9).map { PhotoLife.Statement(text: String($0), evidence: []) }
        XCTAssertEqual(PhotoRecapPresentation.statements(summary: summary, fields: [Array(rows.prefix(4)), Array(rows.suffix(5))]), rows)
        XCTAssertEqual(PhotoRecapPresentation.statements(summary: summary, fields: []), [summary])
        XCTAssertEqual(PhotoRecapPresentation.statements(summary: nil, fields: []), [])
    }

    func testReadingOnlyShowsRealIndexFieldsAndNoTripFromVisitID() throws {
        let json = #"{"photos":[{"asset_id":"a","date":"2026-03-14T20:12","places":["Ramen shop"],"location":{"city":"Tokyo","country":"JP","neighborhood":null},"labels":[{"label":"Noodles","probability":0.95}],"food":{"dishes":["Ramen"],"cuisines":["cuisine:japanese"]},"visit_id":"v"}]}"#
        let reading = try XCTUnwrap(PhotoRecapReading.parse(Data(json.utf8), id: "a"))
        XCTAssertEqual(reading.lines.map(\.label), ["PLACE", "WHEN", "SEES", "FOOD"])
        XCTAssertEqual(reading.lines.map(\.value), ["Ramen shop · Tokyo · JP", "Sat, Mar 14, 2026 · 8:12 PM", "Noodles", "Ramen · Japanese"])
        XCTAssertNil(PhotoRecapReading.parse(Data(json.utf8), id: "other"))
        let empty = #"{"photos":[{"asset_id":"a","date":"","places":[],"labels":[],"location":{"city":null}}]}"#
        XCTAssertEqual(PhotoRecapReading.parse(Data(empty.utf8), id: "a")?.lines, [])
        XCTAssertNil(PhotoRecapReading.parse(Data(#"{"error":"not ready"}"#.utf8), id: "a"))
    }

    func testLateAskCannotNavigateAfterLeavingOrChangingAccountContextOrIndex() {
        let origin = PhotoRecapAskContext(account: "alice", owner: nil, generation: 1)
        XCTAssertTrue(origin.allowsNavigation(current: origin, visible: true))
        XCTAssertFalse(origin.allowsNavigation(current: origin, visible: false))
        XCTAssertFalse(origin.allowsNavigation(current: .init(account: "bob", owner: nil, generation: 1), visible: true))
        XCTAssertFalse(origin.allowsNavigation(current: .init(account: "alice", owner: "family", generation: 1), visible: true))
        XCTAssertFalse(origin.allowsNavigation(current: .init(account: "alice", owner: nil, generation: 2), visible: true))
    }

    func testSampleLimitIsExplicitAndUsesActualReturnedCount() {
        XCTAssertEqual(PhotoRecapPresentation.sampleNote(total: 200, returned: 64), "The newest 64 of 200.")
        XCTAssertEqual(PhotoRecapPresentation.sampleNote(total: 200, returned: 12), "The newest 12 of 200.")
        XCTAssertNil(PhotoRecapPresentation.sampleNote(total: 12, returned: 12))
    }
}
