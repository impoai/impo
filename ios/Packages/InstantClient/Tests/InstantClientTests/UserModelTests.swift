import Foundation
import XCTest
@testable import InstantClient

final class UserModelTests: XCTestCase {
    func testModelDecodesWithDefaultsForMissingLists() throws {
        let model = try JSONDecoder().decode(UserModel.self, from: Data(#"""
        {"portrait":"Working on:\n- Inference partnership","threads":[{"id":"t1","title":"Inference partnership","summary":"Pricing comes next.","status":"paused","lastActivityAt":"2026-10-24T10:00:00.000Z"}],
         "commitments":[{"id":"c1","direction":"mine","counterpart":"Jerry","what":"Send the pricing deck","dueAt":null,"status":"open","closedAt":null},
                        {"id":"c2","direction":"theirs","counterpart":null,"what":"Share the contract","dueAt":"2026-10-30T00:00:00Z","status":"done","closedAt":"2026-10-25T00:00:00Z"}],
         "people":[{"id":"p1","name":"Jerry","relation":"partnership lead","aliases":[],"lastSeenAt":"2026-10-24T10:00:00Z"}]}
        """#.utf8))
        XCTAssertEqual(model.threads.first?.status, "paused")
        XCTAssertEqual(model.commitments.map(\.isOpen), [true, false])
        XCTAssertNil(model.commitments[1].counterpart)
        XCTAssertEqual(model.people.first?.relation, "partnership lead")
        XCTAssertFalse(model.isEmpty)
        XCTAssertTrue(try JSONDecoder().decode(UserModel.self, from: Data(#"{"portrait":""}"#.utf8)).isEmpty)
    }

    func testProfileCarriesLocationAndPatchSendsNameAndCity() async throws {
        let profile = try JSONDecoder().decode(AccountProfile.self, from: Data(#"""
        {"onboarded":true,"displayName":"Alex","location":{"city":"Shanghai","country":"China","capturedAt":"2026-10-25T00:00:00Z","source":"manual"}}
        """#.utf8))
        XCTAssertEqual(profile.location, TodayLocation(city: "Shanghai", country: "China", capturedAt: "2026-10-25T00:00:00Z", source: .manual))
        XCTAssertNil(try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true}"#.utf8)).location)

        let client = makeClient()
        UserModelProtocol.bodies = []
        _ = try await client.updateProfile(links: ProfileLinks(github: "alex"), linksPrompted: true, displayName: "Alex")
        _ = try await client.updateProfile(location: TodayLocation(city: "Taipei", country: "Taiwan", capturedAt: "2026-10-25T00:00:00Z", source: .device))
        _ = try await client.updateProfile(clearLocation: true)
        let bodies = UserModelProtocol.bodies
        XCTAssertEqual(bodies[0]["displayName"] as? String, "Alex")
        XCTAssertNotNil(bodies[0]["links"], "the name travels in the same request as the links")
        XCTAssertEqual((bodies[1]["location"] as? [String: Any])?["source"] as? String, "device")
        XCTAssertTrue(bodies[2]["location"] is NSNull)
        XCTAssertEqual(bodies[2].count, 1)
    }

    func testCloseAndForgetUseTheContractPaths() async throws {
        let client = makeClient()
        UserModelProtocol.requests = []
        let model = try await client.closeCommitment("c1", as: .dropped)
        XCTAssertEqual(model.commitments.first?.status, "dropped")
        try await client.forgetUserModel(.people, id: "p1")
        _ = try await client.userModel()
        XCTAssertEqual(UserModelProtocol.requests, [
            "PATCH /instant/api/v1/user-model/commitments/c1 dropped",
            "DELETE /instant/api/v1/user-model/people/p1 ",
            "GET /instant/api/v1/user-model ",
        ])
    }

    func testProfileCarriesSpeechInputAndPatchSendsIt() async throws {
        XCTAssertEqual(try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true,"speechInput":"doubao"}"#.utf8)).speechInput, "doubao")
        XCTAssertNil(try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true}"#.utf8)).speechInput)
        XCTAssertNil(try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true,"speechInput":1}"#.utf8)).speechInput)

        let client = makeClient()
        UserModelProtocol.bodies = []
        _ = try await client.updateProfile(speechInput: "gemini")
        _ = try await client.updateProfile(displayName: "Alex")
        let bodies = UserModelProtocol.bodies
        XCTAssertEqual(bodies[0] as NSDictionary, ["speechInput": "gemini"] as NSDictionary)
        XCTAssertNil(bodies[1]["speechInput"])
    }

    private func makeClient() -> InstantClient {
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [UserModelProtocol.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        return InstantClient(baseURL: URL(string: "https://user-model.test/instant")!, bearerToken: "alice", session: session)
    }
}

private final class UserModelProtocol: URLProtocol, @unchecked Sendable {
    nonisolated(unsafe) static var bodies: [[String: Any]] = []
    nonisolated(unsafe) static var requests: [String] = []
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "user-model.test" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        var bytes = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable { let n = stream.read(&buffer, maxLength: buffer.count); if n <= 0 { break }; bytes.append(buffer, count: n) }
        }
        let body = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any] ?? [:]
        let path = request.url?.path ?? ""
        Self.requests.append("\(request.httpMethod ?? "") \(path) \(body["status"] as? String ?? "")")
        let response: String
        if path.hasSuffix("/profile") {
            Self.bodies.append(body)
            response = #"{"onboarded":true}"#
        } else if request.httpMethod == "DELETE" {
            response = #"{"status":"deleted"}"#
        } else {
            response = #"{"portrait":"","threads":[],"people":[],"commitments":[{"id":"c1","direction":"mine","counterpart":"Jerry","what":"Send","dueAt":null,"status":"dropped","closedAt":"2026-10-25T00:00:00Z"}]}"#
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(response.utf8)); client?.urlProtocolDidFinishLoading(self)
    }
}
