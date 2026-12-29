import Foundation
import XCTest
import InstantClient
@testable import Instant

@MainActor
final class ConnectorsModelTests: XCTestCase {
    private func fixture() throws -> (ConnectorsModel, URLSession, UserDefaults) {
        let suite = "ConnectorsModelTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        addTeardownBlock { UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite) }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [ConnectorStateURLProtocol.self]
        let session = URLSession(configuration: configuration)
        addTeardownBlock { session.invalidateAndCancel() }
        return (makeModel(session: session, defaults: defaults), session, defaults)
    }

    private func makeModel(session: URLSession, defaults: UserDefaults) -> ConnectorsModel {
        let model = ConnectorsModel(session: session, defaults: defaults)
        addTeardownBlock {
            let pending = await model.pause()
            await pending?.value
        }
        return model
    }

    func testServerStatusAndEndpointIdentityAreScoped() async throws {
        let (model, _, _) = try fixture()
        model.configure(endpoint: URL(string: "http://connected.gmail.test")!, identityTag: "first", tokenProvider: StaticInstantToken("first"))
        model.resume()
        XCTAssertFalse(model.isRefreshingShelf, "Returning to chat must not read the apps shelf")
        model.reload()
        try await settled(model)
        XCTAssertTrue(model.loaded)
        XCTAssertEqual(model.connector("gmail")?.status, .connected)
        XCTAssertEqual(model.active.map(\.toolkit), ["gmail"])
        XCTAssertEqual(model.suggested.map(\.toolkit), ["googlecalendar"])
        XCTAssertEqual(model.search("ynab").map(\.toolkit), ["ynab"])
        XCTAssertEqual(model.search("").map(\.name), ["Gmail", "Google Calendar", "YNAB"])
        XCTAssertNil(model.authorization, "Loading the shelf must not start OAuth")

        let token = ConnectorTokenProbe()
        model.configure(endpoint: URL(string: "http://connected.gmail.test")!, identityTag: "second", tokenProvider: token)
        XCTAssertTrue(model.connectors.isEmpty, "An account's status must not carry into another auth scope")
        let refresh = try XCTUnwrap(model.reload())
        model.configure(endpoint: nil, identityTag: "second", tokenProvider: token)
        await refresh.value
        let tokenRequests = await token.requests
        XCTAssertEqual(tokenRequests, 0, "An obsolete refresh must stop before it asks for credentials")
        XCTAssertTrue(refresh.isCancelled)
        XCTAssertTrue(model.connectors.isEmpty, "A stale request cannot re-enable a connection in Demo")
        XCTAssertFalse(model.isAvailable)
        XCTAssertNil(model.authorization)
    }

    func testTheServersExpiredCountDrivesTheNoticeAndItsOrderIsKept() async throws {
        let (model, _, _) = try fixture()
        model.configure(endpoint: URL(string: "http://connected.gmail.test")!, identityTag: "healthy", tokenProvider: StaticInstantToken("healthy"))
        model.resume()
        model.reload()
        try await settled(model)
        XCTAssertEqual(model.expiredCount, 0, "Connected and disconnected apps need nothing")
        XCTAssertNil(model.attentionNotice)

        model.configure(endpoint: URL(string: "http://expired.gmail.test")!, identityTag: "expired", tokenProvider: StaticInstantToken("expired"))
        XCTAssertEqual(model.expiredCount, 0, "A new scope starts without another account's state")
        model.resume()
        model.reload()
        try await settled(model)
        XCTAssertEqual(model.expiredCount, 2, "The server's count, not one counted here")
        XCTAssertEqual(model.attentionNotice, "2 connections need reconnecting")
        XCTAssertEqual(model.active.map(\.toolkit), ["googlecalendar", "gmail"], "The server's order: expired connections first")
        XCTAssertEqual(model.statusText("googlecalendar"), "Connection expired · connect again")
    }

    func testAuthorizationNeedsExplicitConnectAndServerVerification() async throws {
        let (model, _, _) = try fixture()
        model.configure(endpoint: URL(string: "http://disconnected.gmail.test")!, identityTag: "test", tokenProvider: StaticInstantToken("test"))
        model.resume()
        model.reload()
        try await settled(model)
        XCTAssertEqual(model.connector("googlecalendar")?.status, .disconnected)
        XCTAssertNil(model.authorization)
        model.connect("googlecalendar")
        try await settled(model)
        XCTAssertEqual(model.authorization?.url.scheme, "https")
        XCTAssertEqual(model.authorization?.toolkit, "googlecalendar")
        XCTAssertEqual(model.awaitingToolkit, "googlecalendar")
        XCTAssertEqual(model.active.map(\.toolkit), ["googlecalendar"], "An app awaiting authorization is listed with the active ones")

        model.authorization = nil
        model.refreshStatus("googlecalendar", checkAuthorization: true)
        try await settled(model)
        XCTAssertEqual(model.connector("googlecalendar")?.status, .disconnected, "Dismissing OAuth cannot assert success")
        XCTAssertNil(model.awaitingToolkit)
    }

    func testInsecureAuthorizationAndBackgroundCommandsAreRejected() async throws {
        let (model, _, _) = try fixture()
        model.configure(endpoint: URL(string: "http://insecure.gmail.test")!, identityTag: "test", tokenProvider: StaticInstantToken("test"))
        model.connect("gmail")
        try await settled(model)
        XCTAssertNil(model.authorization)
        XCTAssertNotNil(model.error)
        XCTAssertEqual(model.errorToolkit, "gmail")
        model.pause()
        model.connect("gmail")
        XCTAssertFalse(model.isBusy)
        XCTAssertNil(model.authorization)
    }

    func testKeptShelfIsAvailableDuringRefreshAndIsolatesAccountOwnerAndEndpoint() async throws {
        let (model, session, defaults) = try fixture()
        let reopened = makeModel(session: session, defaults: defaults)
        let endpoint = URL(string: "http://expired.gmail.test")!
        let token = StaticInstantToken("test")
        model.configure(endpoint: endpoint, identityTag: "account", tokenProvider: token, ownerID: "group")
        model.reload()
        try await settled(model)

        reopened.configure(endpoint: endpoint, identityTag: "account", tokenProvider: token, ownerID: "group")
        XCTAssertTrue(reopened.loaded)
        XCTAssertEqual(reopened.connectors, model.connectors)
        XCTAssertEqual(reopened.expiredCount, 2)
        let refresh = try XCTUnwrap(reopened.reload())
        XCTAssertTrue(reopened.isRefreshingShelf)
        XCTAssertFalse(reopened.isBusy)
        XCTAssertEqual(reopened.connector("gmail")?.status, .connected)

        reopened.configure(endpoint: endpoint, identityTag: "different", tokenProvider: token, ownerID: "group")
        XCTAssertFalse(reopened.loaded)
        reopened.configure(endpoint: endpoint, identityTag: "account", tokenProvider: token, ownerID: "other-group")
        XCTAssertFalse(reopened.loaded)
        reopened.configure(endpoint: URL(string: "http://connected.gmail.test")!, identityTag: "account", tokenProvider: token, ownerID: "group")
        await refresh.value
        XCTAssertTrue(refresh.isCancelled)
        XCTAssertFalse(reopened.loaded)
        XCTAssertTrue(reopened.connectors.isEmpty)
    }

    func testConnectorRequestChecksCancellationAfterFetchingItsToken() async throws {
        let (_, session, _) = try fixture()
        let client = InstantClient(baseURL: URL(string: "http://connected.gmail.test")!,
                                   tokenProvider: CancellingConnectorToken(), session: session)
        let refresh = Task { try await client.connectors() }
        do {
            _ = try await refresh.value
            XCTFail("A cancelled refresh must finish before it reaches URLSession")
        } catch is CancellationError {}
    }

    private func settled(_ model: ConnectorsModel) async throws {
        for _ in 0..<200 {
            if !model.isBusy && !model.isRefreshingShelf { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Connector request did not settle")
    }
}

private actor ConnectorTokenProbe: InstantTokenProvider {
    private(set) var requests = 0

    func token() -> String {
        requests += 1
        return "test"
    }
}

private struct CancellingConnectorToken: InstantTokenProvider {
    func token() async throws -> String {
        withUnsafeCurrentTask { $0?.cancel() }
        return "test"
    }
}

private final class ConnectorStateURLProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasSuffix(".gmail.test") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        guard let url = request.url else { return }
        let json: String
        if url.path.hasSuffix("/connect") {
            let scheme = url.host == "insecure.gmail.test" ? "http" : "https"
            json = "{\"redirectURL\":\"\(scheme)://authorization.example.test/start\",\"expiresAt\":\"2026-12-01T00:00:00Z\"}"
        } else if url.path == "/api/v1/connectors" {
            let gmail = url.host == "connected.gmail.test" ? #""status":"connected","email":"example@example.test""# : #""status":"disconnected""#
            let calendar = url.host == "expired.gmail.test" ? #""status":"expired""# : #""status":"disconnected""#
            // The server lists connections that need reconnecting first and counts them; the
            // expired fixture's count (2) deliberately differs from its rows, so a local count fails.
            let expired = url.host == "expired.gmail.test"
            let calendarRow = #"{"toolkit":"googlecalendar","name":"Google Calendar","featured":true,"# + calendar + "}"
            let gmailRow = #"{"toolkit":"gmail","name":"Gmail","featured":true,"#
                + (expired ? #""status":"connected","email":"example@example.test""# : gmail) + "}"
            json = #"{"connectors":["# + (expired ? calendarRow + "," + gmailRow : gmailRow + "," + calendarRow)
                + #",{"toolkit":"ynab","name":"YNAB","featured":false,"status":"disconnected"}],"expired":"# + (expired ? "2" : "0") + "}"
        } else {
            json = url.host == "connected.gmail.test" && url.path.hasSuffix("/gmail") ? #"{"status":"connected","email":"example@example.test"}"# : #"{"status":"disconnected"}"#
        }
        let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(json.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}
