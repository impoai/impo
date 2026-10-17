import Foundation
import XCTest
@testable import InstantClient

final class DeviceRecoveryTests: XCTestCase {
    func testRecoveryStatesDecodeAndUnknownStatesCannotOfferExecution() throws {
        for status in ["pending", "running", "completed", "cancelled", "expired", "failed"] {
            let value = try JSONDecoder().decode(DeviceRecovery.self, from: DeviceRecoveryProtocol.record(status: status))
            XCTAssertEqual(value.status.rawValue, status)
            XCTAssertEqual(value.isTerminal, !["pending", "running"].contains(status))
            XCTAssertEqual(value.deviceId, "original-phone")
        }
        XCTAssertThrowsError(try JSONDecoder().decode(DeviceRecovery.self, from: DeviceRecoveryProtocol.record(status: "execute_automatically")))
    }

    func testOwnedRoutesCarryExactDeviceAndRetryIdentity() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [DeviceRecoveryProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://device-recovery.invalid")!, bearerToken: "fixture-owner", session: session)
        let recoveries = try await client.deviceRecoveries()
        XCTAssertEqual(recoveries.count, 1)
        let receipt = try await client.continueDeviceRecovery(id: "owned-read", deviceId: "original-phone", clientMessageId: "stable-command")
        XCTAssertEqual(receipt.submissionId, "continued-turn")
        XCTAssertEqual(receipt.recovery.status, .running)
        let cancelled = try await client.cancelDeviceRecovery(id: "owned-read")
        XCTAssertEqual(cancelled.status, .cancelled)
    }
}

private final class DeviceRecoveryProtocol: URLProtocol, @unchecked Sendable {
    static func record(status: String) -> Data {
        Data("""
        {"id":"owned-read","conversationId":"main","messageId":"original-message","deviceId":"original-phone","toolName":"ios_get_health_summary","title":"Read your Health data","detail":"Your iPhone is needed to finish this request.","status":"\(status)","createdAt":"2026-10-16T10:00:00Z","expiresAt":"2026-10-23T10:00:00Z"}
        """.utf8)
    }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "device-recovery.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer fixture-owner")
        XCTAssertNil(request.url?.query)
        let body: String
        switch request.url?.path {
        case "/api/v1/device-recoveries":
            XCTAssertEqual(request.httpMethod, "GET")
            body = "{\"recoveries\":[\(String(decoding: Self.record(status: "pending"), as: UTF8.self))]}"
        case "/api/v1/device-recoveries/owned-read/continue":
            XCTAssertEqual(request.httpMethod, "POST")
            XCTAssertEqual(try? JSONSerialization.jsonObject(with: requestBody()) as? [String: String], ["deviceId": "original-phone", "clientMessageId": "stable-command"])
            body = "{\"recovery\":\(String(decoding: Self.record(status: "running"), as: UTF8.self)),\"messageId\":\"continued-message\",\"submissionId\":\"continued-turn\"}"
        case "/api/v1/device-recoveries/owned-read/cancel":
            XCTAssertEqual(request.httpMethod, "POST")
            XCTAssertEqual(try? JSONSerialization.jsonObject(with: requestBody()) as? [String: String], [:])
            body = "{\"recovery\":\(String(decoding: Self.record(status: "cancelled"), as: UTF8.self))}"
        default: XCTFail("Unexpected device recovery route"); return
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: request.url?.lastPathComponent == "continue" ? 202 : 200,
            httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    private func requestBody() -> Data {
        if let data = request.httpBody { return data }
        guard let stream = request.httpBodyStream else { return Data() }
        stream.open(); defer { stream.close() }
        var result = Data(), buffer = [UInt8](repeating: 0, count: 1024)
        while stream.hasBytesAvailable {
            let count = stream.read(&buffer, maxLength: buffer.count)
            guard count > 0 else { break }
            result.append(buffer, count: count)
        }
        return result
    }
    override func stopLoading() {}
}
