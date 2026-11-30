import XCTest
@testable import InstantClient

final class GadgetLiveChoiceTests: XCTestCase {
    private func gadget(_ id: String, online: Bool, live: Bool = false) throws -> Gadget {
        let liveJSON = live ? #","live":{"by":"app","startedAt":"2026-10-25T08:00:00Z","apps":1}"# : ""
        let json = #"{"pairingId":"\#(id)","nodeId":"n-\#(id)","name":"Gadget \#(id)","online":\#(online)\#(liveJSON)}"#
        return try JSONDecoder().decode(Gadget.self, from: Data(json.utf8))
    }

    func testNoGadgetsMeansNonePaired() {
        XCTAssertEqual(GadgetLiveChoice([]), .nonePaired)
    }

    func testOnlyOfflineGadgetsMeansNoneOnline() throws {
        XCTAssertEqual(GadgetLiveChoice([try gadget("a", online: false), try gadget("b", online: false)]), .noneOnline)
    }

    func testOneOnlineGadgetStartsAtOnce() throws {
        let online = try gadget("b", online: true)
        XCTAssertEqual(GadgetLiveChoice([try gadget("a", online: false), online]), .start(online))
    }

    func testSeveralOnlineGadgetsArePickedWithRunningLiveFirst() throws {
        let a = try gadget("a", online: true), b = try gadget("b", online: true, live: true), c = try gadget("c", online: false)
        XCTAssertEqual(GadgetLiveChoice([a, b, c]), .pick([b, a]))
    }
}
