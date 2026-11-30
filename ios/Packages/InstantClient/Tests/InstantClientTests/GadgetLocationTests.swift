import XCTest
@testable import InstantClient

final class GadgetLocationTests: XCTestCase {
    private func gadget(_ location: String = "null") throws -> Gadget {
        try JSONDecoder().decode(Gadget.self, from: Data("""
        {"pairingId":"p","nodeId":"desk","name":"Desk","online":false,"location":\(location)}
        """.utf8))
    }
    func testLocationLineAndPinAreApproximateEvenWhenOffline() throws {
        let city = try gadget(#"{"source":"ip","city":"Shenzhen","region":"Guangdong","country":"CN","latitude":22.5,"longitude":114.1,"at":"2026-11-24T00:00:00Z"}"#)
        XCTAssertEqual(city.locationLabel, "Near Shenzhen, CN")
        XCTAssertEqual(city.location?.showsPin, true)
        XCTAssertEqual(GadgetLocation.mapRadius, 25_000)
        XCTAssertNil(try gadget().locationLabel)
    }
    func testInvalidCoordinateNeverGetsAPin() throws {
        let city = try gadget(#"{"source":"ip","city":"Shenzhen","country":"CN","latitude":91,"longitude":114.1,"at":"2026-11-24T00:00:00Z"}"#)
        XCTAssertEqual(city.location?.showsPin, false)
    }
}
