import XCTest
import UIKit
@testable import Instant

@MainActor final class IconRenderingTests: XCTestCase {
    func testEveryProductVectorLoadsAndDrawsInBothAppearances() throws {
        let names = Set(ImpoIconNames.assets.values).sorted()
        let width = 560.0, cell = 70.0
        for dark in [false, true] {
            let renderer = UIGraphicsImageRenderer(size: CGSize(width: width, height: ceil(Double(names.count) / 8) * cell))
            let catalog = renderer.image { context in
                (dark ? UIColor(red: 0.09, green: 0.12, blue: 0.11, alpha: 1) : UIColor(red: 0.96, green: 0.93, blue: 0.89, alpha: 1)).setFill()
                context.fill(CGRect(origin: .zero, size: CGSize(width: width, height: ceil(Double(names.count) / 8) * cell)))
                for (index, name) in names.enumerated() {
                    // These are catalog values; aliases are checked separately below.
                    guard let icon = UIImage(named: "ImpoIcon-\(name)") else { XCTFail("Missing icon asset: \(name)"); continue }
                    XCTAssertEqual(icon.size, CGSize(width: 24, height: 24), name)
                    let x = Double(index % 8) * cell, y = Double(index / 8) * cell
                    let color: UIColor = dark ? .init(red: 0.67, green: 0.80, blue: 0.69, alpha: 1) : .init(red: 0.15, green: 0.30, blue: 0.24, alpha: 1)
                    icon.withTintColor(color, renderingMode: .alwaysOriginal).draw(in: CGRect(x: x + 23, y: y + 10, width: 24, height: 24))
                    (name as NSString).draw(in: CGRect(x: x + 2, y: y + 40, width: cell - 4, height: 27), withAttributes: [.font: UIFont.systemFont(ofSize: 8), .foregroundColor: color])
                }
            }
            let attachment = XCTAttachment(image: catalog)
            attachment.name = dark ? "Lucide catalog dark" : "Lucide catalog light"
            attachment.lifetime = .keepAlways
            add(attachment)
        }
        for alias in ImpoIconNames.assets.keys { XCTAssertNotNil(ImpoIcon.image(named: alias), alias) }
    }
}
