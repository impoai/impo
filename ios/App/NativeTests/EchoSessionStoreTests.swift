import Foundation
import XCTest
@testable import Instant

final class EchoSessionStoreTests: XCTestCase {
    /// A session file written by an earlier build (before `registered` and `liveBatchIds`) still loads, and with it
    /// every other session in the store: the registration and the uploads depend on this list.
    func testSessionFilesFromEarlierBuildsStillDecode() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try ListeningStore(scope: "old-sessions", root: root)
        let sessions = EchoSessionStore(store: store)
        let fresh = LocalEchoSession(id: UUID().uuidString.lowercased(), startedAt: Date(), plannedEndAt: Date().addingTimeInterval(3600), timeZone: "Asia/Shanghai")
        try sessions.save(fresh)
        let old = """
        {"id":"0f1f3f5e-2a9c-4b8e-9c0d-1b2c3d4e5f60","startedAt":780000000,"plannedEndAt":780003600,"timeZone":"Asia/Shanghai","endedAt":780001000,"reason":"manual","synced":true,"source":"iPhone"}
        """
        let directory = store.directory.appendingPathComponent("Sessions", isDirectory: true)
        try old.data(using: .utf8)!.write(to: directory.appendingPathComponent("0f1f3f5e-2a9c-4b8e-9c0d-1b2c3d4e5f60.json"))
        let loaded = try sessions.sessions()
        XCTAssertEqual(loaded.count, 2)
        let earlier = try XCTUnwrap(loaded.first { $0.id == "0f1f3f5e-2a9c-4b8e-9c0d-1b2c3d4e5f60" })
        XCTAssertEqual(earlier.registered, false); XCTAssertNil(earlier.liveBatchIds); XCTAssertEqual(earlier.synced, true); XCTAssertEqual(earlier.reason, .manual)
        XCTAssertEqual(try XCTUnwrap(loaded.first { $0.id == fresh.id }).registered, false)
    }
}
