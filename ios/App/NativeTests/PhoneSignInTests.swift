import ClerkKit
import XCTest
@testable import Instant

@MainActor
final class PhoneSignInTests: XCTestCase {
    private func clerkError(_ code: String) -> Error {
        try! JSONDecoder().decode(ClerkAPIError.self, from: Data("{\"code\":\"\(code)\",\"message\":\"Couldn't find your account.\"}".utf8))
    }

    private func signUp(_ status: SignUp.Status, session: String? = nil) -> SignUp {
        SignUp(id: "sign_up", status: status, requiredFields: [], optionalFields: [], missingFields: [], unverifiedFields: [],
               verifications: [:], passwordEnabled: false, createdSessionId: session, abandonAt: Date())
    }

    func testNumbersValidateAndBecomeE164ForTheChosenCountry() {
        XCTAssertEqual(PhoneNumbers.e164("(415) 555-0123", region: "US"), "+14155550123")
        XCTAssertEqual(PhoneNumbers.e164("020 7946 0958", region: "GB"), "+442079460958")
        XCTAssertEqual(PhoneNumbers.e164("+44 20 7946 0958", region: "US"), "+442079460958")
        XCTAssertNil(PhoneNumbers.e164("555-0123", region: "US"))
        XCTAssertNil(PhoneNumbers.e164("+12", region: "US"))
    }

    func testTypingFormatsAndAPlusPrefixSwitchesTheCountry() {
        XCTAssertEqual(PhoneNumbers.entry("4155550123", region: "US").national, "(415) 555-0123")
        let pasted = PhoneNumbers.entry("+44 20 7946 0958", region: "US")
        XCTAssertEqual(pasted.region, "GB")
        XCTAssertEqual(PhoneNumbers.e164(pasted.national, region: pasted.region), "+442079460958")
        XCTAssertEqual(PhoneNumbers.entry("+1 604 555 0123", region: "US").region, "CA")
        let mobile = PhoneNumbers.entry("+44 7400 123456", region: "US")
        XCTAssertEqual(mobile.region, "GB")
        XCTAssertEqual(mobile.national, "07400 123456")
    }

    func testCountriesAreSearchableAndShownWithFlagAndCode() {
        XCTAssertEqual(PhoneNumbers.flag("US"), "🇺🇸")
        XCTAssertEqual(PhoneNumbers.country("CA")?.dialCode, 1)
        XCTAssertTrue(PhoneNumbers.search("44").contains { $0.id == "GB" })
        XCTAssertTrue(PhoneNumbers.search("de").contains { $0.id == "DE" })
        XCTAssertFalse(PhoneNumbers.countries.contains { $0.id == "001" })
        XCTAssertEqual(PhoneNumbers.defaultRegion(Locale(identifier: "en_GB")), "GB")
        // A Chinese device opens the phone field on its own country: China +86, Taiwan +886.
        XCTAssertEqual(PhoneNumbers.defaultRegion(Locale(identifier: "zh-Hans_CN")), "CN")
        XCTAssertEqual(PhoneNumbers.defaultRegion(Locale(identifier: "zh-Hant_TW")), "TW")
        XCTAssertEqual(PhoneNumbers.defaultRegion(Locale(identifier: "en")), "US")
        XCTAssertEqual(PhoneNumbers.display("+14155550100"), "🇺🇸 +1 415 555 0100")
        XCTAssertEqual(PhoneNumbers.search("can").first?.id, "CA")
    }

    func testInvalidNumberNeverReachesClerk() async {
        let service = FakePhoneService()
        let flow = PhoneSignInFlow(service: service) {}
        await flow.sendCode(to: "12345")
        XCTAssertEqual(flow.step, .phone)
        XCTAssertNotNil(flow.error)
        XCTAssertNil(service.signedInNumber)
    }

    func testKnownNumberSignsInAndActivatesBeforeCompleting() async {
        let service = FakePhoneService()
        var completed = false
        let flow = PhoneSignInFlow(service: service) {
            XCTAssertEqual(service.activated, ["session_A"])
            completed = true
        }
        await flow.sendCode(to: "4155550123")
        XCTAssertEqual(flow.step, .code)
        XCTAssertEqual(service.signedInNumber, "+14155550123")
        XCTAssertNil(service.signedUpNumber)
        service.signInResult = SignIn(id: "attempt", status: .complete, createdSessionId: "session_A")
        await flow.verify(code: " 424242 ")
        XCTAssertEqual(service.codes, ["424242"])
        XCTAssertTrue(completed)
        XCTAssertEqual(flow.step, .complete)
    }

    func testAMainlandChinaNumberGetsImpoCodeAndSignsInWithItsTicket() async {
        let service = FakePhoneService()
        var completed = false
        let flow = PhoneSignInFlow(service: service) { completed = true }
        await flow.sendCode(to: "+86 139 1234 5678")
        XCTAssertEqual(flow.step, .code)
        XCTAssertEqual(service.chinaSent, ["+8613912345678"])
        XCTAssertNil(service.signedInNumber)
        await flow.resend()
        XCTAssertEqual(service.chinaSent, ["+8613912345678", "+8613912345678"])
        await flow.verify(code: "424242")
        XCTAssertEqual(service.codes, ["424242"])
        XCTAssertEqual(service.activated, ["session_CN"])
        XCTAssertTrue(completed)
    }

    func testAServerWithoutChinaSmsFallsBackToClerk() async {
        let service = FakePhoneService()
        service.chinaAvailable = false
        let flow = PhoneSignInFlow(service: service) {}
        await flow.sendCode(to: "+8613912345678")
        XCTAssertEqual(flow.step, .code)
        XCTAssertEqual(service.signedInNumber, "+8613912345678")
    }

    func testOtherNumbersNeverTakeTheChinaRoute() async {
        let service = FakePhoneService()
        let flow = PhoneSignInFlow(service: service) {}
        await flow.sendCode(to: "+85291234567")
        XCTAssertEqual(service.chinaSent, [])
        XCTAssertEqual(service.signedInNumber, "+85291234567")
    }

    func testUnknownNumberCreatesAccountWithTheSameCodeScreen() async {
        let service = FakePhoneService()
        service.signInFailure = clerkError("form_identifier_not_found")
        let flow = PhoneSignInFlow(service: service) {}
        await flow.sendCode(to: "+1 415 555 0123")
        XCTAssertEqual(flow.step, .code)
        XCTAssertEqual(service.signedUpNumber, "+14155550123")
        service.signUpResult = signUp(.complete, session: "session_B")
        await flow.verify(code: "424242")
        XCTAssertEqual(service.activated, ["session_B"])
        XCTAssertEqual(flow.step, .complete)
    }

    func testOtherSignInFailuresDoNotCreateAccounts() async {
        let service = FakePhoneService()
        service.signInFailure = clerkError("form_param_format_invalid")
        let flow = PhoneSignInFlow(service: service) {}
        await flow.sendCode(to: "4155550123")
        XCTAssertEqual(flow.step, .phone)
        XCTAssertNotNil(flow.error)
        XCTAssertNil(service.signedUpNumber)
    }

    func testACountryWithoutTextCodesHasItsOwnSentence() async {
        for registered in [true, false] {
            let service = FakePhoneService()
            let refused = clerkError("unsupported_country_code")
            service.signInFailure = registered ? refused : clerkError("form_identifier_not_found")
            service.signUpFailure = refused
            let flow = PhoneSignInFlow(service: service) {}
            await flow.sendCode(to: "+53 5 1234567")
            XCTAssertEqual(flow.step, .phone)
            XCTAssertEqual(flow.error, "Text codes aren't available in this country.")
            XCTAssertEqual(service.signedUpNumber, registered ? nil : "+5351234567")
        }
    }

    func testWrongCodeStaysOnCodeScreenWithoutActivation() async {
        let service = FakePhoneService()
        let flow = PhoneSignInFlow(service: service) { XCTFail("A rejected code must not complete") }
        await flow.sendCode(to: "4155550123")
        service.verifyFailure = clerkError("form_code_incorrect")
        await flow.verify(code: "000000")
        XCTAssertEqual(flow.step, .code)
        XCTAssertNotNil(flow.error)
        XCTAssertTrue(service.activated.isEmpty)
    }

    func testIncompleteSignUpNeverActivates() async {
        let service = FakePhoneService()
        service.signInFailure = clerkError("form_identifier_not_found")
        service.signUpResult = signUp(.missingRequirements)
        let flow = PhoneSignInFlow(service: service) { XCTFail("Incomplete sign-up must not complete") }
        await flow.sendCode(to: "4155550123")
        await flow.verify(code: "424242")
        XCTAssertEqual(flow.step, .code)
        XCTAssertNotNil(flow.error)
        XCTAssertTrue(service.activated.isEmpty)
    }

    func testResendUsesTheActiveAttemptAndChangeNumberResets() async {
        let service = FakePhoneService()
        service.signInFailure = clerkError("form_identifier_not_found")
        let flow = PhoneSignInFlow(service: service) {}
        await flow.sendCode(to: "4155550123")
        await flow.resend()
        XCTAssertEqual(service.resends, ["sign_up"])
        flow.changeNumber()
        XCTAssertEqual(flow.step, .phone)
        await flow.verify(code: "424242")
        XCTAssertNotNil(flow.error)
        XCTAssertTrue(service.activated.isEmpty)
    }
}

@MainActor
private final class FakePhoneService: PhoneSignInService {
    var signInResult = SignIn(id: "attempt", status: .needsFirstFactor)
    var signUpResult = SignUp(id: "sign_up", status: .missingRequirements, requiredFields: [], optionalFields: [], missingFields: [],
                              unverifiedFields: [], verifications: [:], passwordEnabled: false, abandonAt: Date())
    var signInFailure: Error?
    var signUpFailure: Error?
    var verifyFailure: Error?
    var signedInNumber: String?
    var signedUpNumber: String?
    var codes: [String] = []
    var resends: [String] = []
    var activated: [String] = []

    func signIn(phoneNumber: String) async throws -> SignIn {
        signedInNumber = phoneNumber
        if let signInFailure { throw signInFailure }
        return SignIn(id: "attempt", status: .needsFirstFactor)
    }
    func resend(_ signIn: SignIn) async throws -> SignIn { resends.append("sign_in"); return signIn }
    func verify(_ signIn: SignIn, code: String) async throws -> SignIn {
        codes.append(code)
        if let verifyFailure { throw verifyFailure }
        return signInResult
    }
    func signUp(phoneNumber: String) async throws -> SignUp {
        signedUpNumber = phoneNumber
        if let signUpFailure { throw signUpFailure }
        return SignUp(id: "sign_up", status: .missingRequirements, requiredFields: [], optionalFields: [], missingFields: [],
                      unverifiedFields: [], verifications: [:], passwordEnabled: false, abandonAt: Date())
    }
    func resend(_ signUp: SignUp) async throws -> SignUp { resends.append("sign_up"); return signUp }
    func verify(_ signUp: SignUp, code: String) async throws -> SignUp {
        codes.append(code)
        if let verifyFailure { throw verifyFailure }
        return signUpResult
    }
    func activate(sessionID: String) async throws { activated.append(sessionID) }

    var chinaAvailable = true
    var chinaSent: [String] = []
    var chinaResult = SignIn(id: "ticket", status: .complete, createdSessionId: "session_CN")
    func sendChinaCode(phoneNumber: String) async throws -> Bool { chinaSent.append(phoneNumber); return chinaAvailable }
    func chinaSignIn(phoneNumber: String, code: String) async throws -> SignIn { codes.append(code); return chinaResult }
}
