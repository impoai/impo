import XCTest
@testable import InstantClient

/// contracts/share-to-impo.md, Choosing the space: the list a share asks with, and where a waiting share goes. The same
/// cases as Android `ShareSpacesTest`.
final class ShareToImpoTests: XCTestCase {
    private let smiths = "7B0F4D36-5B8A-4F53-9D1E-0C4C2B8B9A11"
    private let lins = "0c4c2b8b-9a11-4f53-9d1e-7b0f4d365b8a"
    private var families: [(id: String, name: String)] { [(smiths, "The Smiths"), (lins, "The Lins")] }

    func testTheListIsTheSwitchsSpacesInItsOrderWithTheOpenOneMarked() {
        let inPersonal = ShareSpaceRules.spaces(personal: true, families: families, activeOwner: nil)
        XCTAssertEqual(inPersonal.map(\.name), [FamilyText.personal, "The Smiths", "The Lins"])
        XCTAssertEqual(inPersonal.map(\.active), [true, false, false])
        XCTAssertNil(inPersonal[0].ownerId)
        XCTAssertEqual(inPersonal.map(\.key), [ShareSpaceRules.personal, smiths.lowercased(), lins])

        let inLins = ShareSpaceRules.spaces(personal: true, families: families, activeOwner: lins.uppercased())
        XCTAssertEqual(inLins.map(\.name), [FamilyText.personal, "The Smiths", "The Lins"], "the open space is marked, not moved")
        XCTAssertEqual(inLins.map(\.active), [false, false, true])
    }

    func testSomeoneWithOnlyAFamilyHasNoPersonalRow() {
        let spaces = ShareSpaceRules.spaces(personal: false, families: [(smiths, "The Smiths")], activeOwner: smiths)
        XCTAssertEqual(spaces, [ShareSpaceRules.Space(ownerId: smiths, name: "The Smiths", active: true)])
    }

    func testAFamilyListedTwiceAppearsOnce() {
        let spaces = ShareSpaceRules.spaces(personal: true, families: [(smiths, "The Smiths"), (smiths.lowercased(), "Smiths again")], activeOwner: nil)
        XCTAssertEqual(spaces.map(\.name), [FamilyText.personal, "The Smiths"])
    }

    func testOneSpaceSkipsTheList() {
        let personalOnly = ShareSpaceRules.spaces(personal: true, families: [], activeOwner: nil)
        XCTAssertEqual(ShareSpaceRules.step(chosen: nil, spaces: personalOnly, known: true, activeOwner: nil), .take)
        let familyOnly = ShareSpaceRules.spaces(personal: false, families: [(smiths, "The Smiths")], activeOwner: smiths)
        XCTAssertEqual(ShareSpaceRules.step(chosen: nil, spaces: familyOnly, known: true, activeOwner: smiths), .take)
    }

    func testSeveralSpacesAskOnceTheyAreKnown() {
        let spaces = ShareSpaceRules.spaces(personal: true, families: families, activeOwner: nil)
        XCTAssertEqual(ShareSpaceRules.step(chosen: nil, spaces: spaces, known: false, activeOwner: nil), .wait)
        XCTAssertEqual(ShareSpaceRules.step(chosen: nil, spaces: spaces, known: true, activeOwner: nil), .ask)
    }

    func testAShareNeverGoesAnywhereBeforeTheSpacesAreKnown() {
        let personalSoFar = ShareSpaceRules.spaces(personal: true, families: [], activeOwner: nil)
        XCTAssertEqual(ShareSpaceRules.step(chosen: nil, spaces: personalSoFar, known: false, activeOwner: nil), .wait,
                       "a Family the device does not know yet may still be listed")
    }

    func testTheChosenSpaceTakesTheShareOnceItIsOpen() {
        let before = ShareSpaceRules.spaces(personal: true, families: families, activeOwner: nil)
        XCTAssertEqual(ShareSpaceRules.step(chosen: ShareSpaceRules.key(smiths), spaces: before, known: true, activeOwner: nil), .wait,
                       "Personal's composer never takes a share chosen for a Family")
        let after = ShareSpaceRules.spaces(personal: true, families: families, activeOwner: smiths.lowercased())
        XCTAssertEqual(ShareSpaceRules.step(chosen: ShareSpaceRules.key(smiths), spaces: after, known: false, activeOwner: smiths.lowercased()), .take)
        XCTAssertEqual(ShareSpaceRules.step(chosen: ShareSpaceRules.personal, spaces: before, known: true, activeOwner: nil), .take)
    }

    func testAChoiceNoLongerListedAsksAgainOrGoesToTheOnlySpaceLeft() {
        let withoutLins = ShareSpaceRules.spaces(personal: true, families: [(smiths, "The Smiths")], activeOwner: nil)
        XCTAssertEqual(ShareSpaceRules.step(chosen: lins, spaces: withoutLins, known: true, activeOwner: nil), .ask)
        let personalOnly = ShareSpaceRules.spaces(personal: true, families: [], activeOwner: nil)
        XCTAssertEqual(ShareSpaceRules.step(chosen: lins, spaces: personalOnly, known: true, activeOwner: nil), .take)
    }

    func testTheOnlySpaceTakesTheShareOnlyOnceItIsOpen() {
        let groupOnly = ShareSpaceRules.spaces(personal: false, families: [(id: smiths, name: "The Smiths")], activeOwner: nil)
        XCTAssertEqual(ShareSpaceRules.step(chosen: nil, spaces: groupOnly, known: true, activeOwner: nil), .wait,
                       "someone with only a Group, still in Personal at a first launch: Personal's composer never takes it")
        XCTAssertEqual(ShareSpaceRules.step(chosen: nil, asking: true, spaces: groupOnly, known: true, activeOwner: nil), .wait)
        XCTAssertEqual(ShareSpaceRules.step(chosen: nil, spaces: groupOnly, known: true, activeOwner: smiths.lowercased()), .take)
        XCTAssertEqual(ShareSpaceRules.step(chosen: nil, spaces: [], known: true, activeOwner: nil), .take)
    }

    func testAListAlreadyShowingStaysWhileItListsSeveralSpaces() {
        let spaces = ShareSpaceRules.spaces(personal: true, families: families, activeOwner: nil)
        XCTAssertEqual(ShareSpaceRules.step(chosen: nil, asking: true, spaces: spaces, known: false, activeOwner: nil), .ask,
                       "a list showing does not close while the spaces are read again")
        XCTAssertEqual(ShareSpaceRules.step(chosen: ShareSpaceRules.personal, asking: true, spaces: spaces, known: true, activeOwner: nil), .take)
    }

    func testAListThatDropsToOneSpaceClosesAndTheOpenSpaceTakesTheShare() {
        let groupOnly = ShareSpaceRules.spaces(personal: false, families: [(id: smiths, name: "The Smiths")], activeOwner: smiths)
        XCTAssertEqual(ShareSpaceRules.step(chosen: nil, asking: true, spaces: groupOnly, known: true, activeOwner: smiths), .take,
                       "one space is never a list")
        XCTAssertEqual(ShareSpaceRules.step(chosen: nil, asking: true, spaces: groupOnly, known: false, activeOwner: smiths), .wait)
    }

    func testAShareWithNothingUsableAsksNothing() {
        let spaces = ShareSpaceRules.spaces(personal: true, families: families, activeOwner: nil)
        XCTAssertEqual(ShareSpaceRules.step(usable: false, chosen: nil, spaces: spaces, known: false, activeOwner: nil), .take)
    }

    func testTheSpacesAreKnownFromThisLaunchsListAKeptFamilyOrFamilyOff() {
        XCTAssertFalse(ShareSpaceRules.known(contextsRead: false, keptFamily: false, familyOff: false))
        XCTAssertTrue(ShareSpaceRules.known(contextsRead: true, keptFamily: false, familyOff: false))
        XCTAssertTrue(ShareSpaceRules.known(contextsRead: false, keptFamily: true, familyOff: false))
        XCTAssertTrue(ShareSpaceRules.known(contextsRead: false, keptFamily: false, familyOff: true))
    }
}
