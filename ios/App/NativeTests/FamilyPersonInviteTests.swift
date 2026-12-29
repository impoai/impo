import InstantClient
import XCTest
@testable import Instant

final class FamilyPersonInviteTests: XCTestCase {
    func testEmailAndPhoneUseTheSameField() {
        XCTAssertEqual(PersonInviteInput.parse(" 123Alice@Example.COM ", region: "US"), .email("123alice@example.com"))
        XCTAssertNil(PersonInviteInput.parse("alice@example", region: "US"))
        XCTAssertNil(PersonInviteInput.parse("a b@example.com", region: "US"))
        XCTAssertNil(PersonInviteInput.parse("1-800-FLOWERS", region: "US"))
        XCTAssertNil(PersonInviteInput.parse("555", region: "US"))
        XCTAssertTrue(PersonInviteInput.showsCountry(""))
        XCTAssertTrue(PersonInviteInput.showsCountry("(415) 555"))
        XCTAssertFalse(PersonInviteInput.showsCountry("alice"))
        XCTAssertFalse(PersonInviteInput.showsCountry("+86 138"))
    }

    func testPhoneUsesTheDeviceRegionOrTheExplicitInternationalPrefix() {
        let china = PhoneNumbers.defaultRegion(Locale(identifier: "zh_CN"))
        XCTAssertEqual(china, "CN")
        XCTAssertEqual(PhoneNumbers.country(china)?.dialCode, 86)
        XCTAssertEqual(PersonInviteInput.parse("138 0013 8000", region: china), .phone("+8613800138000"))
        XCTAssertEqual(PersonInviteInput.parse("(415) 555-0100", region: "US"), .phone("+14155550100"))
        XCTAssertEqual(PersonInviteInput.parse("+86 138 0013 8000", region: "US"), .phone("+8613800138000"))
        XCTAssertNil(PersonInviteInput.parse("+86 +138 0013 8000", region: "US"))
    }

    func testReceiptsNameTheAccountOrAskForAText() {
        let known = FamilyMember(id: "known", status: "pending", person: FamilyPerson(userId: "bob", name: "Bob"), delivery: "app")
        let email = FamilyMember(id: "email", status: "pending", contact: "b•••@example.com", delivery: "email")
        let held = FamilyMember(id: "held", status: "pending", contact: "••••0100", delivery: "text")
        let phone = InviteCandidate.typed(.phone("+14155550100"))
        let mail = InviteCandidate.typed(.email("bob@example.com"))
        XCTAssertEqual(FamilyModel.outcome(mail, member: known).result, .invited)
        XCTAssertEqual(FamilyModel.outcome(phone, member: known).result, .invited)
        XCTAssertEqual(FamilyModel.outcome(phone, member: held), InviteOutcome(candidate: phone, result: .needsText("+14155550100"), memberId: "held"))
        XCTAssertEqual(FamilyModel.outcome(mail, member: email).result, .emailSent("bob@example.com"))
        XCTAssertTrue(held.awaitsText)
        XCTAssertFalse(email.awaitsText)
    }

    func testOnlyAPhoneWithNoAccountFallsBackToAText() throws {
        let phone = InviteCandidate.typed(.phone("+14155550100"))
        let noAccount = try apiError(status: 404, code: "account_not_found")
        XCTAssertEqual(FamilyModel.failure(phone, noAccount), .needsText("+14155550100"))
        XCTAssertEqual(FamilyModel.failure(.typed(.email("bob@example.com")), noAccount), .failed(FamilyText.message(for: noAccount)))
        let noGroup = try apiError(status: 404, code: "not_found")
        XCTAssertEqual(FamilyModel.failure(phone, noGroup), .failed(FamilyText.message(for: noGroup)))
    }

    func testDuplicateIsAlreadyInvitedAndLimitsStayErrors() throws {
        let phone = InviteCandidate.typed(.phone("+14155550100"))
        let duplicate = try apiError(status: 409, code: "already_member")
        XCTAssertEqual(FamilyModel.failure(phone, duplicate), .already(FamilyText.message(for: duplicate)))
        let full = try apiError(status: 409, code: "member_limit")
        XCTAssertEqual(FamilyModel.failure(phone, full), .failed(FamilyText.message(for: full)))
        let throttled = try apiError(status: 429, code: "rate_limited")
        XCTAssertEqual(FamilyModel.failure(phone, throttled), .failed(FamilyText.message(for: throttled)))
        let offline = URLError(.notConnectedToInternet)
        XCTAssertEqual(FamilyModel.failure(phone, offline), .failed(FamilyText.message(for: offline)))
    }

    private func apiError(status: Int, code: String) throws -> InstantAPIError {
        let data = try JSONSerialization.data(withJSONObject: ["statusCode": status, "code": code, "message": "", "retryable": false])
        return try JSONDecoder().decode(InstantAPIError.self, from: data)
    }
}
