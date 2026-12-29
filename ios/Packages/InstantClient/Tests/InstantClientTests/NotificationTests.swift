import Foundation
import XCTest
@testable import InstantClient

final class NotificationTests: XCTestCase {
    func testOwnedSettingsRegistrationAndRevocationTransport() async throws {
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [NotificationURLProtocol.self]
        let session = URLSession(configuration: config); defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://push.test/instant")!, bearerToken: "alice", session: session)
        let settings = try await client.updateNotificationPreference(.tasks, enabled: false)
        XCTAssertFalse(settings.tasks); XCTAssertTrue(settings.chat); XCTAssertTrue(settings.brief)
        let receipt = try await client.registerPush(installationId: "installation", installationSecret: "secret", revision: 2,
            registrationId: "registration", token: nil, enabled: false, language: "zh-Hant")
        XCTAssertEqual(receipt.registrationId, "registration")
        try await client.revokePush(installationId: "installation", installationSecret: "secret", revision: 3, registrationId: "registration")
    }
    func testPushRoutesFenceAccountAndExpiryAndIgnoreUnknownCategories() throws {
        let registration = UUID().uuidString.lowercased()
        var data = ["version": "1", "eventId": UUID().uuidString, "registrationId": registration,
                    "targetId": UUID().uuidString, "category": "tasks", "expiresAt": "2026-10-01T01:00:00.000Z"]
        let route = try XCTUnwrap(PushRoute(data: data))
        let now = ISO8601DateFormatter().date(from: "2026-10-01T00:00:00Z")!
        XCTAssertTrue(route.isCurrent(registration: registration, now: now))
        XCTAssertFalse(route.isCurrent(registration: UUID().uuidString, now: now))
        XCTAssertFalse(route.isCurrent(registration: registration, now: now.addingTimeInterval(3600)))
        data["category"] = "echo"; XCTAssertNil(PushRoute(data: data))
        data["category"] = "unknown"; XCTAssertNil(PushRoute(data: data))
        data["category"] = "chat"; data["version"] = "2"; XCTAssertNil(PushRoute(data: data))
    }
    func testASessionAlertNamesItsSessionAndOtherAlertsNone() throws {
        let session = UUID().uuidString.lowercased()
        var data = ["version": "1", "eventId": UUID().uuidString, "registrationId": UUID().uuidString, "targetId": UUID().uuidString,
                    "category": "tasks", "expiresAt": "2026-10-01T01:00:00.000Z", "sessionId": session, "appBadge": "3"]
        XCTAssertEqual(try XCTUnwrap(PushRoute(data: data)).sessionId, session)
        data["sessionId"] = nil
        XCTAssertNil(try XCTUnwrap(PushRoute(data: data)).sessionId)
        XCTAssertEqual(NotificationCategory.allCases.filter(\.isSession), [.chat, .tasks, .scheduledTasks])
    }

    func testAClearPushNamesItsSession() {
        let clear = PushClear(data: ["version": "1", "type": "clear", "sessionId": "s1", "registrationId": "r1", "aps": ["content-available": 1]])
        XCTAssertEqual(clear?.sessionId, "s1")
        XCTAssertNil(PushClear(data: ["version": "1", "type": "badge", "appBadge": "2"]), "a badge update clears nothing")
        XCTAssertNil(PushClear(data: ["type": "clear"]))
        XCTAssertNil(PushClear(data: ["type": "clear", "sessionId": ""]))
        XCTAssertNil(PushClear(data: ["category": "chat", "sessionId": "s1"]), "an alert is not a clear")
    }

    private var delivered: [DeliveredAlert] {
        [DeliveredAlert(identifier: "a", threadIdentifier: "S1", data: ["category": "chat", "sessionId": "S1"]),
         DeliveredAlert(identifier: "b", threadIdentifier: "s2", data: ["category": "tasks"]),
         DeliveredAlert(identifier: "c", threadIdentifier: "impo-brief", data: ["category": "brief"]),
         DeliveredAlert(identifier: "d", threadIdentifier: "impo-reminders", data: ["category": "reminders", "sessionId": "s1"]),
         DeliveredAlert(identifier: "e", threadIdentifier: "", data: ["localAlert": "rewind"]),
         DeliveredAlert(identifier: "f", threadIdentifier: "s3", data: ["category": "scheduledTasks", "sessionId": "s3"])]
    }

    func testDeliveredAlertsBelongToASessionOnlyAsSessionAlerts() {
        XCTAssertEqual(delivered.map(\.sessionId), ["S1", "s2", nil, nil, nil, "s3"])
    }

    func testAClearRemovesOnlyThatSessionsAlerts() {
        XCTAssertEqual(NotificationClearRules.identifiers(clearing: "s1", in: delivered), ["a"], "the thread matches in any case")
        XCTAssertEqual(NotificationClearRules.identifiers(clearing: "s2", in: delivered), ["b"])
        XCTAssertEqual(NotificationClearRules.identifiers(clearing: "s9", in: delivered), [])
        XCTAssertEqual(NotificationClearRules.identifiers(clearing: "impo-brief", in: delivered), [], "Today's alerts are not a session's")
    }

    func testAForegroundRemovesTheAlertsOfSessionsAlreadyRead() {
        let waiting = [SessionReadState(sessionId: "s1", lastReadSeq: 3, unreadCount: 2), SessionReadState(sessionId: "s2", lastReadSeq: 3, unread: false)]
        XCTAssertEqual(NotificationClearRules.identifiers(read: waiting, in: delivered), ["b", "f"],
                       "s1 is listed with unread items; s2 is read and s3 is not listed; Today, reminders and local alerts stay")
        XCTAssertEqual(NotificationClearRules.identifiers(read: [], in: delivered), ["a", "b", "f"])
    }

    /// contracts/gadget-sharing.md, Notifications: a setting of its own that older servers leave out, and a banner while open.
    func testSharingAlertsHaveTheirOwnSettingAndShowWhileOpen() throws {
        let data = ["version": "1", "eventId": UUID().uuidString, "registrationId": UUID().uuidString,
                    "targetId": UUID().uuidString, "category": "gadgets", "expiresAt": "2026-10-01T01:00:00.000Z"]
        XCTAssertEqual(try XCTUnwrap(PushRoute(data: data)).category, .gadgets)
        XCTAssertTrue(try JSONDecoder().decode(NotificationPreferences.self, from: Data(#"{"chat":true,"tasks":true,"brief":true}"#.utf8)).gadgets)
        var preferences = try JSONDecoder().decode(NotificationPreferences.self, from: Data(#"{"chat":true,"tasks":true,"brief":true,"gadgets":false}"#.utf8))
        XCTAssertFalse(preferences[.gadgets]); preferences[.gadgets] = true; XCTAssertTrue(preferences.gadgets)
        XCTAssertEqual(NotificationCategory.allCases.filter(\.showsInForeground), [.reminders, .gadgets, .family], "Family alerts come from another person too (contracts/family.md)")
    }
}
private final class NotificationURLProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "push.test" }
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
        let valid: Bool; let response: String
        switch request.httpMethod {
        case "PATCH":
            valid = request.url?.path == "/instant/api/v1/notifications/settings" && Set(body.keys) == ["tasks"] && body["tasks"] as? Bool == false
            response = #"{"chat":true,"tasks":false,"brief":true}"#
        case "PUT":
            valid = request.url?.path == "/instant/api/v1/notifications/installations/installation" && body["token"] is NSNull && body["platform"] as? String == "ios" && body["foreground"] == nil && body["revision"] as? Int == 2 && body["language"] as? String == "zh-TW"
            response = #"{"registrationId":"registration"}"#
        case "DELETE":
            valid = request.url?.path == "/instant/api/v1/notifications/installations/installation" && Set(body.keys) == ["installationSecret", "registrationId", "revision"] && body["revision"] as? Int == 3
            response = #"{"revoked":true}"#
        default: valid = false; response = ""
        }
        guard valid, request.value(forHTTPHeaderField: "Authorization") == "Bearer alice",
              request.value(forHTTPHeaderField: "Accept-Language") == InterfaceLanguage.current else {
            client?.urlProtocol(self, didFailWithError: InstantClientError.invalidResponse); return
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(response.utf8)); client?.urlProtocolDidFinishLoading(self)
    }
}
