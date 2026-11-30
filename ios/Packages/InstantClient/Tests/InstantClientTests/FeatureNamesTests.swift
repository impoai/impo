import XCTest
@testable import InstantClient

final class FeatureNamesTests: XCTestCase {
    func testPhotoRecapHasOneNameAcrossPersonalAndFamilySurfaces() {
        XCTAssertEqual(FeatureNames.photoRecap, "Photo Recap")
    }

    func testTheBackgroundFeedIsNamedMoments() {
        XCTAssertEqual(FeatureNames.moments, "Moments")
    }
}
