import XCTest
import Foundation
import InstantClient
@testable import Instant

@MainActor final class TodayModelTests: XCTestCase {
    func testCancelledRefreshDoesNotShowFailureAndNextRefreshWorks() async throws {
        let (model, session) = makeModel("hold")
        defer { session.invalidateAndCancel() }
        let refresh = Task { await model.refresh() }
        while !model.isLoading { await Task.yield() }
        // Allow URLSession to start, then mimic SwiftUI cancelling its view task.
        try await Task.sleep(for: .milliseconds(100))
        refresh.cancel()
        await refresh.value
        XCTAssertNil(model.error)
        XCTAssertFalse(model.isLoading)
        XCTAssertFalse(model.loaded)
        let next = InstantClient(baseURL: URL(string: "https://empty.today-test.invalid/instant")!, bearerToken: "test", session: session)
        model.configure(scope: "user", client: next)
        await model.refresh()
        XCTAssertNil(model.error)
        XCTAssertFalse(model.isLoading)
        XCTAssertTrue(model.briefs.isEmpty)
        XCTAssertFalse(model.hasMore)
        XCTAssertTrue(model.loaded, "A successful empty response is loaded too")
        model.configure(scope: "another-user", client: next)
        XCTAssertFalse(model.loaded, "A different account cannot inherit the loaded flag")
    }
    func testURLSessionCancellationIsNotAVisibleErrorEvenWithoutTaskCancellation() async {
        let (model, session) = makeModel("cancel")
        defer { session.invalidateAndCancel() }
        await model.refresh()
        XCTAssertNil(model.error)
        XCTAssertFalse(model.isLoading)
        await model.loadSettings()
        XCTAssertNil(model.error)
    }
    func testRealHTTPAndNetworkFailuresRemainVisibleAndRecover() async {
        for scenario in ["server-error", "offline"] {
            let (model, session) = makeModel(scenario)
            defer { session.invalidateAndCancel() }
            await model.refresh()
            XCTAssertNotNil(model.error, scenario)
            XCTAssertFalse(model.isLoading)
            model.configure(scope: "user", client: InstantClient(baseURL: URL(string: "https://empty.today-test.invalid/instant")!, bearerToken: "test", session: session))
            await model.refresh()
            XCTAssertNil(model.error, "A successful empty response clears the previous failure")
        }
    }

    func testDateFilterUsesTheRequestedDayAndKeepsTheUnfilteredCache() async throws {
        let scope = "dates-\(UUID().uuidString)"
        let (model, session) = makeModel("dates", scope: scope)
        defer { session.invalidateAndCancel() }
        await model.refresh()
        let ids = model.briefs.map(\.id)
        let date = try XCTUnwrap(model.briefs.last?.localDate)
        XCTAssertGreaterThan(Set(model.briefs.map(\.localDate)).count, 1)

        await model.filter(date)
        XCTAssertEqual(model.filterDate, date)
        XCTAssertFalse(model.briefs.isEmpty)
        XCTAssertTrue(model.briefs.allSatisfy { $0.localDate == date })
        let reopened = TodayModel()
        reopened.configure(scope: scope, client: nil)
        XCTAssertEqual(reopened.briefs.map(\.id), ids)

        await model.filter(nil)
        XCTAssertNil(model.filterDate)
        XCTAssertEqual(model.briefs.map(\.id), ids)
    }

    private func makeModel(_ scenario: String, scope: String = "user") -> (TodayModel, URLSession) {
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [TodayModelProtocol.self]
        let session = URLSession(configuration: config)
        let model = TodayModel()
        model.configure(scope: scope, client: InstantClient(baseURL: URL(string: "https://\(scenario).today-test.invalid/instant")!, bearerToken: "test", session: session))
        return (model, session)
    }
}

private final class TodayModelProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasSuffix(".today-test.invalid") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let scenario = request.url!.host!.components(separatedBy: ".")[0]
        if scenario == "hold" { return }
        if scenario == "cancel" || scenario == "offline" {
            client?.urlProtocol(self, didFailWithError: URLError(scenario == "cancel" ? .cancelled : .notConnectedToInternet)); return
        }
        XCTAssertEqual(request.url?.path, "/instant/api/v1/today/briefs")
        let query = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems
        let expected = [URLQueryItem(name: "limit", value: "10"), URLQueryItem(name: "cardVersion", value: "6")]
        if scenario == "dates" {
            XCTAssertEqual(query?.filter { $0.name != "date" }, expected)
            let date = query?.first { $0.name == "date" }?.value
            let posts = TodayPreview.briefs.filter { date == nil || $0.localDate == date }
            do {
                let data = try JSONEncoder().encode(["briefs": posts])
                client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
                client?.urlProtocol(self, didLoad: data)
                client?.urlProtocolDidFinishLoading(self)
            } catch { client?.urlProtocol(self, didFailWithError: error) }
            return
        }
        XCTAssertEqual(query, expected)
        let failed = scenario == "server-error"
        let body = failed ? #"{"error":{"code":"internal_error","message":"Server error","retryable":true},"requestId":"today-test-request"}"# : #"{"briefs":[],"nextCursor":null}"#
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: failed ? 500 : 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

extension TodayModelTests {
    func testSuggestionSettingWaitsForTheServerAndARefusalKeepsTheSavedValue() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [TodaySettingsProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let model = TodayModel()
        model.configure(scope: "settings", client: InstantClient(baseURL: URL(string: "https://accept.today-settings.invalid")!, bearerToken: "test", session: session))
        await model.loadSettings()
        XCTAssertEqual(model.settings?.enabled, true)
        let write = Task { try await model.save(enabled: false) }
        await Task.yield()
        XCTAssertEqual(model.settings?.enabled, true, "A pending write cannot claim the choice is saved")
        try await write.value
        XCTAssertEqual(model.settings?.enabled, false)
        model.configure(scope: "settings", client: InstantClient(baseURL: URL(string: "https://refuse.today-settings.invalid")!, bearerToken: "test", session: session))
        do { try await model.save(enabled: true); XCTFail("A refused write must report failure") }
        catch { XCTAssertEqual((error as? InstantAPIError)?.statusCode, 400) }
        XCTAssertEqual(model.settings?.enabled, false)
    }
}

private final class TodaySettingsProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasSuffix(".today-settings.invalid") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        XCTAssertEqual(request.url?.path, "/api/v1/today/settings")
        let refused = request.url?.host?.hasPrefix("refuse.") == true
        let reading = request.httpMethod == "GET"
        let body = refused ? #"{"error":{"code":"invalid_request","message":"Synthetic refusal","retryable":false}}"# : reading ? #"{"settings":{"enabled":true}}"# : #"{"settings":{"enabled":false}}"#
        DispatchQueue.global().asyncAfter(deadline: .now() + .milliseconds(80)) { [self] in
            client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: refused ? 400 : 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: Data(body.utf8))
            client?.urlProtocolDidFinishLoading(self)
        }
    }
    override func stopLoading() {}
}
