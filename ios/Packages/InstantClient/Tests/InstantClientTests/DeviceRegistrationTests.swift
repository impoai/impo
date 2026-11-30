import XCTest
@testable import InstantClient

final class DeviceRegistrationTests: XCTestCase {
    private let personal = "http://impo.test|clerk:alice"
    private let tools = ["impo_open_url", "impo_list_calendar_events"]

    func testASendUsesTheHeldIdOfItsAccountAndTools() {
        let held = HeldDeviceRegistration(scope: personal, deviceID: "device-1", tools: tools)
        XCTAssertEqual(HeldDeviceRegistration.usableID(held, scope: personal, tools: tools), "device-1")
    }

    func testNothingHeldMeansRegisterFirst() {
        XCTAssertNil(HeldDeviceRegistration.usableID(nil, scope: personal, tools: tools))
    }

    func testChangedCapabilitiesRegisterAgain() {
        let held = HeldDeviceRegistration(scope: personal, deviceID: "device-1", tools: tools)
        XCTAssertNil(HeldDeviceRegistration.usableID(held, scope: personal, tools: tools + ["impo_search_contacts"]), "a new permission")
        XCTAssertNil(HeldDeviceRegistration.usableID(held, scope: personal, tools: ["impo_open_url"]), "a revoked permission")
    }

    func testAnotherAccountsIdIsNeverUsed() {
        let held = HeldDeviceRegistration(scope: personal, deviceID: "device-1", tools: tools)
        XCTAssertNil(HeldDeviceRegistration.usableID(held, scope: "http://impo.test|clerk:bob", tools: tools))
        XCTAssertNil(HeldDeviceRegistration.usableID(held, scope: "http://other.test|clerk:alice", tools: tools), "another server")
    }
}
