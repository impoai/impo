import XCTest
import InstantClient
@testable import Instant

/// Chosen photos shared with a Family (contracts/family-everyday.md, Shared photos): the queue of picked photos not
/// shared yet, the work's key, and what the card says for each choice.
final class FamilyChosenPhotosTests: XCTestCase {
    private var defaults: UserDefaults!
    private let suite = "FamilyChosenPhotosTests"

    override func setUp() {
        super.setUp()
        defaults = UserDefaults(suiteName: suite)
        defaults.removePersistentDomain(forName: suite)
    }

    override func tearDown() {
        defaults.removePersistentDomain(forName: suite)
        super.tearDown()
    }

    /// The queue keeps the order picked, per account and Family, and empties to nothing.
    func testTheQueueIsPerAccountAndFamilyInTheOrderPicked() {
        let lins = FamilyLibrarySharer.key(account: "alice", family: "lins"), smiths = FamilyLibrarySharer.key(account: "alice", family: "smiths")
        XCTAssertEqual(lins, "alice|lins")
        ChosenQueue.write(["B/1", "A/1", "C/1"], lins, defaults: defaults)
        XCTAssertEqual(ChosenQueue.read(lins, defaults: defaults), ["B/1", "A/1", "C/1"])
        XCTAssertEqual(ChosenQueue.read(smiths, defaults: defaults), [], "another Family's queue is its own")
        ChosenQueue.remove(["A/1", "unknown"], lins, defaults: defaults)
        XCTAssertEqual(ChosenQueue.read(lins, defaults: defaults), ["B/1", "C/1"])
        ChosenQueue.remove(["B/1", "C/1"], lins, defaults: defaults)
        XCTAssertNil(defaults.object(forKey: "instant.familyChosen.alice|lins"), "an empty queue leaves nothing behind")
        // The key starts with instant., so signing out removes it with the account's other choices.
        ChosenQueue.write(["B/1"], lins, defaults: defaults)
        XCTAssertTrue(defaults.dictionaryRepresentation().keys.contains { $0.hasPrefix("instant.familyChosen.") })
    }

    @MainActor func testTheCardSaysWhatEachChoiceShares() {
        XCTAssertEqual(FamilyText.photoRules(onPhone: true), [
            "Everyone in the group sees the photos you share",
            "They can ask Impo about them",
            "Originals stay on your phone",
        ])
        XCTAssertEqual(FamilyText.photoRules(onPhone: false).last, "Originals stay on your device")
        XCTAssertEqual(FamilyPhotoText.rangeDetail(.chosen), "Only the photos you pick.")
        XCTAssertEqual(FamilyPhotoText.rowDetail(.chosen, .shared(3)), "Chosen photos · 3 photos shared")
        XCTAssertEqual(FamilyPhotoText.chosenLine(.shared(1)), "1 photo shared")
        XCTAssertNil(FamilyPhotoText.chosenLine(.working(done: 0, total: 2)))
        XCTAssertEqual(FamilyPhotoText.automaticAction(.recent), "Share the last 3 months")
        XCTAssertEqual(FamilyPhotoText.automaticWarning(.recent, "The Lins"),
                       "Shares the last 3 months and new photos with The Lins. Older shares end.")
        XCTAssertEqual(FamilyPhotoText.automaticWarning(.all, "The Lins"), "Shares all accessible photos with The Lins, including new ones.")
    }

    /// The library id is one id for this iPhone, the same on every read.
    func testThisIPhoneNamesItsLibraryOnce() {
        let first = PhotoLibraryID.current
        XCTAssertNotNil(UUID(uuidString: first))
        XCTAssertEqual(PhotoLibraryID.current, first)
    }
}
