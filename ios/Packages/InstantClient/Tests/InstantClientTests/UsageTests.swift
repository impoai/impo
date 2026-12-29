import Foundation
import XCTest
@testable import InstantClient

final class UsageTests: XCTestCase {
    func testUsageReadsTheOpenSpace() async throws {
        let (client, session) = fixture("personal", ownerID: nil)
        defer { session.invalidateAndCancel() }
        let usage = try await client.usage()
        XCTAssertEqual(usage, SpaceUsage(percent: 37, resetsAt: "2026-11-30T00:00:00.000Z"))
    }

    func testUsageInAFamilySendsItsOwnerAndReadsItsBoosts() async throws {
        let (client, session) = fixture("family", ownerID: "22222222-2222-4222-8222-222222222222")
        defer { session.invalidateAndCancel() }
        let usage = try await client.usage()
        XCTAssertEqual(usage, SpaceUsage(percent: 100, resetsAt: "2026-11-29T16:00:00.000Z", boosts: 2))
        XCTAssertTrue(usage.isBoosted)
        XCTAssertTrue(usage.usesLighterModel)
    }

    func testPersonalUsageHasNoBoosts() async throws {
        let (client, session) = fixture("personal", ownerID: nil)
        defer { session.invalidateAndCancel() }
        let usage = try await client.usage()
        XCTAssertNil(usage.boosts)
        XCTAssertFalse(usage.isBoosted)
    }

    private func fixture(_ scenario: String, ownerID: String?) -> (InstantClient, URLSession) {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [UsageFixtureProtocol.self]
        let session = URLSession(configuration: config)
        return (InstantClient(baseURL: URL(string: "https://\(scenario).usage-test.invalid")!, bearerToken: "swift-usage-test", session: session, ownerID: ownerID), session)
    }
}

private final class UsageFixtureProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasSuffix(".usage-test.invalid") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let scenario = String(request.url!.host!.split(separator: ".")[0])
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer swift-usage-test")
        XCTAssertEqual(request.httpMethod, "GET")
        XCTAssertEqual(request.url?.path, "/api/v1/usage")
        XCTAssertNil(request.url?.query)
        let body: [String: Any]
        if scenario == "family" {
            XCTAssertEqual(request.value(forHTTPHeaderField: "Impo-Owner"), "22222222-2222-4222-8222-222222222222")
            body = ["percent": 100, "resetsAt": "2026-11-29T16:00:00.000Z", "boosts": 2]
        } else {
            XCTAssertNil(request.value(forHTTPHeaderField: "Impo-Owner"))
            body = ["percent": 37, "resetsAt": "2026-11-30T00:00:00.000Z"]
        }
        let response = HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: body))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
