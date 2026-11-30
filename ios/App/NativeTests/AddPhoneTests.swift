import ClerkKit
import XCTest
@testable import Instant

@MainActor
final class AddPhoneTests: XCTestCase {
    private func clerkError(_ code: String) -> Error {
        try! JSONDecoder().decode(ClerkAPIError.self, from: Data("{\"code\":\"\(code)\",\"message\":\"Clerk message\"}".utf8))
    }

    func testNewNumberIsCreatedVerifiedAndUserReloaded() async {
        let service = FakeAddPhoneService()
        let flow = AddPhoneFlow(service: service)
        await flow.sendCode(to: "(415) 555-0123")
        XCTAssertEqual(service.created, ["+14155550123"])
        XCTAssertEqual(service.sent, ["phone_new"])
        XCTAssertEqual(flow.step, .code)
        await flow.verify(code: " 424242 ")
        XCTAssertEqual(service.codes, ["424242"])
        XCTAssertEqual(service.reloads, 1)
        XCTAssertEqual(flow.step, .done)
    }

    func testExistingUnverifiedEntryIsReused() async {
        let service = FakeAddPhoneService()
        service.unverified = PhoneNumber(id: "phone_old", phoneNumber: "+14155550123", reservedForSecondFactor: false, defaultSecondFactor: false)
        let flow = AddPhoneFlow(service: service)
        await flow.sendCode(to: "4155550123")
        XCTAssertTrue(service.created.isEmpty)
        XCTAssertEqual(service.sent, ["phone_old"])
    }

    func testNumberOnAnotherAccountShowsItsOwnMessage() async {
        let service = FakeAddPhoneService()
        service.createFailure = clerkError("form_identifier_exists")
        let flow = AddPhoneFlow(service: service)
        await flow.sendCode(to: "4155550123")
        XCTAssertEqual(flow.step, .phone)
        XCTAssertEqual(flow.error, "This number already belongs to another Impo account.")
    }

    func testWrongCodeStaysOnCodeWithoutReload() async {
        let service = FakeAddPhoneService()
        let flow = AddPhoneFlow(service: service)
        await flow.sendCode(to: "4155550123")
        service.verifyFailure = clerkError("form_code_incorrect")
        await flow.verify(code: "000000")
        XCTAssertEqual(flow.step, .code)
        XCTAssertEqual(flow.error, "That code isn't right. Check it and try again.")
        XCTAssertEqual(service.reloads, 0)
    }

    func testInvalidNumberNeverReachesClerk() async {
        let service = FakeAddPhoneService()
        let flow = AddPhoneFlow(service: service)
        await flow.sendCode(to: "555")
        XCTAssertNotNil(flow.error)
        XCTAssertTrue(service.created.isEmpty)
    }

    func testSkipSavesAndAFailedSaveStillFinishes() async {
        let service = FakeAddPhoneService()
        let flow = AddPhoneFlow(service: service)
        await flow.skip()
        XCTAssertEqual(service.skips, 1)
        service.skipFailure = URLError(.notConnectedToInternet)
        await flow.skip()
        XCTAssertEqual(service.skips, 2)
        XCTAssertFalse(flow.busy)
    }

    func testResendAndChangeNumber() async {
        let service = FakeAddPhoneService()
        let flow = AddPhoneFlow(service: service)
        await flow.sendCode(to: "4155550123")
        await flow.resend()
        XCTAssertEqual(service.sent, ["phone_new", "phone_new"])
        flow.changeNumber()
        XCTAssertEqual(flow.step, .phone)
        XCTAssertNil(flow.pending)
    }
}

@MainActor
private final class FakeAddPhoneService: AddPhoneService {
    var unverified: PhoneNumber?
    var createFailure: Error?
    var verifyFailure: Error?
    var skipFailure: Error?
    var created: [String] = []
    var sent: [String] = []
    var codes: [String] = []
    var reloads = 0
    var skips = 0

    func unverifiedEntry(for phoneNumber: String) -> PhoneNumber? { unverified?.phoneNumber == phoneNumber ? unverified : nil }
    func create(phoneNumber: String) async throws -> PhoneNumber {
        if let createFailure { throw createFailure }
        created.append(phoneNumber)
        return PhoneNumber(id: "phone_new", phoneNumber: phoneNumber, reservedForSecondFactor: false, defaultSecondFactor: false)
    }
    func sendCode(_ entry: PhoneNumber) async throws -> PhoneNumber { sent.append(entry.id); return entry }
    func verify(_ entry: PhoneNumber, code: String) async throws -> PhoneNumber {
        codes.append(code)
        if let verifyFailure { throw verifyFailure }
        return entry
    }
    func reloadUser() async throws { reloads += 1 }
    func saveSkip() async throws {
        skips += 1
        if let skipFailure { throw skipFailure }
    }
}
