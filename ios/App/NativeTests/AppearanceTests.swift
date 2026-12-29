import XCTest
import SwiftUI
@testable import Instant
@testable import ResponseText

@MainActor final class AppearanceTests: XCTestCase {
    func testApplicationBundleAllowsSystemAppearance() {
        XCTAssertNil(Bundle.main.object(forInfoDictionaryKey: "UIUserInterfaceStyle"),
            "A fixed bundle style prevents System from following the device appearance.")
        XCTAssertNil(ImpoAppearance.system.colorScheme)
    }

    private func color(_ value: Color, _ style: UIUserInterfaceStyle) -> UIColor {
        UIColor(value).resolvedColor(with: UITraitCollection(userInterfaceStyle: style))
    }
    private func luminance(_ color: UIColor) -> CGFloat {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        color.getRed(&r, green: &g, blue: &b, alpha: &a)
        func linear(_ value: CGFloat) -> CGFloat { value <= 0.04045 ? value / 12.92 : pow((value + 0.055) / 1.055, 2.4) }
        return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
    }
    private func contrast(_ first: UIColor, _ second: UIColor) -> CGFloat {
        let a = luminance(first), b = luminance(second)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }
    func testSemanticTextAndButtonColorsStayReadableInBothAppearances() {
        for style: UIUserInterfaceStyle in [.light, .dark] {
            for background in [InstantStyle.paper, InstantStyle.paperElevated, InstantStyle.sage] {
                for foreground in [InstantStyle.ink, InstantStyle.muted, InstantStyle.forest, InstantStyle.success, InstantStyle.destructive] {
                    XCTAssertGreaterThanOrEqual(contrast(color(foreground, style), color(background, style)), 4.5)
                }
            }
            XCTAssertGreaterThanOrEqual(contrast(color(InstantStyle.onForest, style), color(InstantStyle.forest, style)), 4.5)
            for background in [InstantStyle.voiceVeilTop, InstantStyle.voiceVeilMiddle, InstantStyle.voiceVeilBottom, InstantStyle.voiceCard] {
                XCTAssertGreaterThanOrEqual(contrast(color(InstantStyle.voiceInk, style), color(background, style)), 7)
                XCTAssertGreaterThanOrEqual(contrast(color(InstantStyle.voiceQuiet, style), color(background, style)), 4.5)
            }
            for wave in [InstantStyle.voiceBlue, InstantStyle.voiceIndigo] {
                XCTAssertGreaterThanOrEqual(contrast(color(wave, style), color(InstantStyle.voiceCard, style)), 3)
            }
            XCTAssertGreaterThanOrEqual(contrast(color(InstantStyle.voiceCancel, style), color(InstantStyle.voiceCancelCard, style)), 3)
            for fill in InstantStyle.voiceFill + InstantStyle.voiceCancelFill {
                XCTAssertGreaterThanOrEqual(contrast(color(InstantStyle.onVoiceFill, style), color(fill, style)), 3)
            }
        }
        XCTAssertNotEqual(color(InstantStyle.paper, .light), color(InstantStyle.paper, .dark))
    }
    func testNativeMarkdownResolvesTheCurrentAppearance() throws {
        for style: UIUserInterfaceStyle in [.light, .dark] {
            let traits = UITraitCollection(userInterfaceStyle: style)
            let config = MarkdownStyleConfig.resolve(layers: [.default, .latexDefault, ResponseTypography.theme(bodySize: 17)], traitCollection: traits)
            let rendered = MarkdownRenderer.renderLaTeX("Readable **text** and `code`.", config: config)
            let foreground = try XCTUnwrap(rendered.attribute(.foregroundColor, at: 0, effectiveRange: nil) as? UIColor)
            XCTAssertGreaterThanOrEqual(contrast(foreground.resolvedColor(with: traits), color(InstantStyle.paper, style)), 4.5)
        }
    }
}
