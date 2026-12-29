import XCTest
import UIKit
@testable import Instant

@MainActor final class AssistantAvatarTests: XCTestCase {
    func testAgentNameUsesTheInterfaceLanguage() throws {
        for (language, expected) in [("zh-Hans", "应诺"), ("zh-Hant", "應諾"), ("en", "Impo")] {
            let path = try XCTUnwrap(Bundle.main.path(forResource: language, ofType: "lproj"))
            let bundle = try XCTUnwrap(Bundle(path: path))
            XCTAssertEqual(String(localized: "Impo", bundle: bundle), expected)
        }
    }

    func testImpoResolvesTheSmileForEachAppearanceAndLoadsBothAnimatedLayers() throws {
        let images = try [UIUserInterfaceStyle.light, .dark].map { style in
            let image = try XCTUnwrap(UIImage(named: AssistantAvatar.asset, in: .main,
                                              compatibleWith: UITraitCollection(userInterfaceStyle: style)))
            XCTAssertEqual(image.cgImage?.width, 512)
            XCTAssertEqual(image.cgImage?.height, 512)
            return try XCTUnwrap(image.pngData())
        }
        XCTAssertNotEqual(images.first, images.last)
        let body = try XCTUnwrap(UIImage(named: "ImpoMarkBody"))
        let face = try XCTUnwrap(UIImage(named: "ImpoMarkDot"))
        XCTAssertEqual(body.size, face.size)
        XCTAssertNotEqual(body.pngData(), face.pngData())
    }

    func testWatchMarksKeepTheirProportionsAtTheSameRequestedSize() throws {
        for points in [16, 42] {
            let mark = try XCTUnwrap(ImpoFeature.impo.bitmap(size: CGFloat(points), scale: 2))
            let rewind = try XCTUnwrap(ImpoFeature.rewind.bitmap(size: CGFloat(points), scale: 2))
            XCTAssertEqual(mark.width, points)
            XCTAssertEqual(mark.height, points * 2)
            XCTAssertEqual(rewind.width, points * 2)
            XCTAssertEqual(rewind.height, points * 2)
        }
    }
}
