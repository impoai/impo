import Foundation
import XCTest
@testable import InstantClient

final class GadgetConversationTests: XCTestCase {
    func testOlderGadgetsRemainReadableWithoutConversationMetadata() throws {
        let gadget = try JSONDecoder().decode(Gadget.self, from: Data(#"{"pairingId":"p","nodeId":"","name":"Desk","online":false}"#.utf8))
        XCTAssertNil(gadget.conversation)
        XCTAssertNil(gadget.capabilities)
        XCTAssertNil(gadget.commands)
        XCTAssertEqual(gadget.connectionLabel, "Awaiting connection")
        XCTAssertFalse(gadget.isOfficial)
        XCTAssertNil(gadget.product)
        XCTAssertNil(gadget.environment)
        XCTAssertFalse(gadget.isSetUp)
        XCTAssertEqual(gadget.originLabel, "Custom · Not set up")
    }

    func testOfficialGadgetIsLabelledWithItsProductAndEnvironment() throws {
        let dev = try JSONDecoder().decode(Gadget.self, from: Data(#"{"pairingId":"p","nodeId":"desk","name":"Desk","online":true,"origin":"official","product":{"id":"impo-desk","name":"Impo Desk"},"environment":"dev"}"#.utf8))
        XCTAssertTrue(dev.isOfficial)
        XCTAssertEqual(dev.product, GadgetProduct(id: "impo-desk", name: "Impo Desk"))
        XCTAssertEqual(dev.originLabel, "Impo Desk · Official · Dev")
        let production = try JSONDecoder().decode(Gadget.self, from: Data(#"{"pairingId":"p","nodeId":"desk","name":"Desk","online":true,"origin":"official","product":{"id":"impo-desk","name":"Impo Desk"},"environment":"production"}"#.utf8))
        XCTAssertEqual(production.originLabel, "Impo Desk · Official")
    }

    func testCustomGadgetIsLabelledWithItsBoundProductOrAsNotSetUp() throws {
        let bound = try JSONDecoder().decode(Gadget.self, from: Data(#"{"pairingId":"p","nodeId":"lamp","name":"Lamp","online":true,"origin":"custom","product":{"id":"lamp","name":"Lamp"},"environment":null}"#.utf8))
        XCTAssertTrue(bound.isSetUp)
        XCTAssertEqual(bound.originLabel, "Lamp · Custom")
        for json in [
            #"{"pairingId":"p","nodeId":"desk","name":"Desk","online":true,"origin":"custom","product":null,"environment":null}"#,
            #"{"pairingId":"p","nodeId":"desk","name":"Desk","online":true,"origin":"official","product":null,"environment":"dev"}"#,
            #"{"pairingId":"p","nodeId":"desk","name":"Desk","online":true,"origin":"partner","product":{"id":"lamp","name":"Lamp"}}"#,
            #"{"pairingId":"p","nodeId":"desk","name":"Desk","online":true,"product":{"id":"lamp","name":"Lamp"}}"#,
        ] {
            let gadget = try JSONDecoder().decode(Gadget.self, from: Data(json.utf8))
            XCTAssertFalse(gadget.isSetUp, json)
            XCTAssertEqual(gadget.originLabel, "Custom · Not set up", json)
        }
    }

    func testCommandsKeepTheServersPrototypeAsGiven() throws {
        let gadget = try JSONDecoder().decode(Gadget.self, from: Data(#"{"pairingId":"p","nodeId":"desk","name":"Desk","online":true,"commands":[{"name":"head.move","description":"Turns the head.","prototype":"head.move(\n  yaw?: number -120…120\n) → {yaw: number}"},{"name":"speaker.stop","description":"","prototype":"speaker.stop() → {}"}]}"#.utf8))
        XCTAssertEqual(gadget.commands?.map(\.name), ["head.move", "speaker.stop"])
        XCTAssertEqual(gadget.commands?.first?.prototype, "head.move(\n  yaw?: number -120…120\n) → {yaw: number}")
        XCTAssertEqual(gadget.commands?.last?.description, "")
    }

    func testOfflineGadgetKeepsItsConversationAndDeviceContext() throws {
        let gadget = try JSONDecoder().decode(Gadget.self, from: Data(#"{"pairingId":"p","nodeId":"desk","name":"Desk","online":false,"conversation":{"taskId":"owned-route"},"capabilities":{"speaker":true,"screen":{"width":240}},"events":[{"name":"picked_up","description":"Lifted from the desk."}],"instructions":"Keep replies brief."}"#.utf8))
        XCTAssertEqual(gadget.connectionLabel, "Offline")
        XCTAssertEqual(gadget.conversation?.taskId, "owned-route")
        XCTAssertEqual(gadget.capabilities?["speaker"], .bool(true))
        XCTAssertEqual(gadget.events?.first?.name, "picked_up")
        XCTAssertEqual(gadget.instructions, "Keep replies brief.")
    }

    func testOpeningUsesAuthenticatedPairingRouteWithoutClientSelectedConversation() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [GadgetConversationProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://gadget-conversation.invalid")!, bearerToken: "fixture-owner", session: session)
        let reference = try await client.openGadgetConversation(pairingId: "owned-pairing")
        XCTAssertEqual(reference.taskId, "owned-route")
    }

    func testRenameAndRemoveUseAuthenticatedPairingRoutes() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [GadgetManagementProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://gadget-management.invalid")!, bearerToken: "fixture-owner", session: session)
        let gadget = try await client.renameGadget(pairingId: "owned-pairing", name: "Studio desk")
        XCTAssertEqual(gadget.name, "Studio desk")
        XCTAssertEqual(gadget.conversation?.taskId, "owned-route")
        try await client.removeGadget(pairingId: "owned-pairing")
    }
}

private final class GadgetManagementProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "gadget-management.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        XCTAssertEqual(request.url?.path, "/api/v1/gadgets/pairings/owned-pairing")
        XCTAssertNil(request.url?.query)
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer fixture-owner")
        if request.httpMethod == "PATCH" {
            var data = request.httpBody ?? Data()
            if let stream = request.httpBodyStream {
                stream.open(); defer { stream.close() }
                var buffer = [UInt8](repeating: 0, count: 1024)
                while stream.hasBytesAvailable {
                    let count = stream.read(&buffer, maxLength: buffer.count)
                    guard count > 0 else { break }
                    data.append(buffer, count: count)
                }
            }
            XCTAssertEqual(try? JSONSerialization.jsonObject(with: data) as? [String: String], ["name": "Studio desk"])
        } else { XCTAssertEqual(request.httpMethod, "DELETE") }
        let body = request.httpMethod == "PATCH"
            ? #"{"pairingId":"owned-pairing","nodeId":"desk","name":"Studio desk","online":false,"conversation":{"taskId":"owned-route"}}"#
            : #"{"status":"unpaired"}"#
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

private final class GadgetConversationProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "gadget-conversation.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        XCTAssertEqual(request.httpMethod, "POST")
        XCTAssertEqual(request.url?.path, "/api/v1/gadgets/pairings/owned-pairing/conversation")
        XCTAssertNil(request.url?.query)
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer fixture-owner")
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(#"{"taskId":"owned-route"}"#.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
