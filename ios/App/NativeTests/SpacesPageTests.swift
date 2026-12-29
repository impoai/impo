import XCTest
import SwiftUI
import InstantClient
@testable import Instant

@MainActor final class SpacesPageTests: XCTestCase {
    func testInitialFacesAreLightGreenWithDarkGreenLettersInBothModes() throws {
        XCTAssertEqual(rgb(InstantStyle.faceFill, .light), 0xD3E8D5)
        XCTAssertEqual(rgb(InstantStyle.faceInitials, .light), 0x264D3D)
        XCTAssertEqual(rgb(InstantStyle.faceFill, .dark), 0x2D4B3B)
        XCTAssertEqual(rgb(InstantStyle.faceInitials, .dark), 0xC3D8C6)
        for style in [UIUserInterfaceStyle.light, .dark] {
            XCTAssertGreaterThanOrEqual(contrast(InstantStyle.faceInitials, InstantStyle.faceFill, style), 4.5, "Initials read on their fill")
        }
        let face = try render(PersonAvatar(name: "Ada Lovelace", imageURL: nil, size: 48))
        let fill = face.rgb(24, 3)
        for shift in [16, 8, 0] {
            XCTAssertEqual(fill >> shift & 255, 0xD3E8D5 >> shift & 255, accuracy: 2, "An initial face fills its circle with light green")
        }
        XCTAssertEqual(face.alpha(1, 1), 0, "People stay circles")
    }

    func testPersonalMarkAndAgentPictureShareTheRoundedSquare() throws {
        XCTAssertEqual(AssistantAvatar.asset, "AvatarImpo")
        for picture in [try render(PersonalMark(size: 48)), try render(AssistantAvatar(size: 48))] {
            XCTAssertEqual(picture.alpha(0, 0), 0, "The corner is rounded")
            XCTAssertGreaterThan(picture.alpha(5, 5), 200, "A 28 % corner, not a circle: this point is outside a 48 circle")
            XCTAssertGreaterThan(picture.alpha(24, 1), 200)
        }
        let sources = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("Sources")
        let owner = try String(contentsOf: sources.appendingPathComponent("OwnerSwitch.swift"), encoding: .utf8)
        let mark = try XCTUnwrap(owner.range(of: "struct PersonalMark: View {")).upperBound
        XCTAssertTrue(owner[mark...].prefix(400).contains(".agentPictureShape(size: size)"), "The Personal mark uses the agent picture's shape")
    }

    func testSharePersonalRowShowsTheMarkOnlyWithoutAKeptAgent() {
        let personal = ShareSpaceRules.Space(ownerId: nil, name: FamilyText.personal, active: false)
        let group = ShareSpaceRules.Space(ownerId: "6a1f0c2e-4b5d-4e6f-8a7b-000000000001", name: "Group 1", active: true)
        XCTAssertTrue(ShareSpacePicker.showsPersonalMark(personal, look: SwitchLook(picture: .none, name: nil)))
        XCTAssertFalse(ShareSpacePicker.showsPersonalMark(personal, look: SwitchLook(picture: .agent, name: String(localized: "Impo"))))
        XCTAssertFalse(ShareSpacePicker.showsPersonalMark(group, look: SwitchLook(picture: .none, name: "Group 1")))
    }

    func testPersonalWithoutAKeptLookShowsThePersonalMarkAndAGroupWithoutFacesTheGroupMark() {
        let ada = LookPerson(name: "Ada", imageUrl: nil)
        XCTAssertEqual(SpacePagePicture.kind(.agent, family: false), .agent)
        XCTAssertEqual(SpacePagePicture.kind(.none, family: false), .personalMark, "No Personal look yet: the Personal mark, never an empty circle")
        XCTAssertEqual(SpacePagePicture.kind(.faces([ada]), family: true), .faces([ada]))
        XCTAssertEqual(SpacePagePicture.kind(.faces([]), family: true), .groupMark)
        XCTAssertEqual(SpacePagePicture.kind(.none, family: true), .groupMark)
    }

    private func rgb(_ color: Color, _ style: UIUserInterfaceStyle) -> Int {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        UIColor(color).resolvedColor(with: UITraitCollection(userInterfaceStyle: style)).getRed(&r, green: &g, blue: &b, alpha: &a)
        return Int((r * 255).rounded()) << 16 | Int((g * 255).rounded()) << 8 | Int((b * 255).rounded())
    }

    private func contrast(_ first: Color, _ second: Color, _ style: UIUserInterfaceStyle) -> CGFloat {
        func luminance(_ value: Int) -> CGFloat {
            func linear(_ channel: Int) -> CGFloat {
                let value = CGFloat(channel) / 255
                return value <= 0.04045 ? value / 12.92 : pow((value + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * linear(value >> 16 & 255) + 0.7152 * linear(value >> 8 & 255) + 0.0722 * linear(value & 255)
        }
        let a = luminance(rgb(first, style)), b = luminance(rgb(second, style))
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    private func render(_ view: some View) throws -> Pixels {
        let renderer = ImageRenderer(content: view.environment(\.colorScheme, .light))
        renderer.scale = 1
        return try XCTUnwrap(Pixels(renderer.cgImage))
    }

}

private struct Pixels {
    let width: Int
    let bytes: [UInt8]

    init?(_ image: CGImage?) {
        guard let image else { return nil }
        width = image.width
        var data = [UInt8](repeating: 0, count: image.width * image.height * 4)
        let drawn = data.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(data: buffer.baseAddress, width: image.width, height: image.height, bitsPerComponent: 8,
                                          bytesPerRow: image.width * 4, space: CGColorSpaceCreateDeviceRGB(),
                                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
            context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
            return true
        }
        guard drawn else { return nil }
        bytes = data
    }

    func alpha(_ x: Int, _ y: Int) -> Int { Int(bytes[(y * width + x) * 4 + 3]) }

    func rgb(_ x: Int, _ y: Int) -> Int {
        let index = (y * width + x) * 4
        return Int(bytes[index]) << 16 | Int(bytes[index + 1]) << 8 | Int(bytes[index + 2])
    }
}
