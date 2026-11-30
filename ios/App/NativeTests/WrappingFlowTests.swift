import XCTest
@testable import Instant

final class WrappingFlowTests: XCTestCase {
    func testWrappedRepliesReserveEveryRowBeforeTheActions() {
        let plan = WrappingFlowPlan(sizes: [CGSize(width: 180, height: 44), CGSize(width: 190, height: 44)],
                                    width: 350, spacing: 8)
        XCTAssertEqual(plan.size, CGSize(width: 350, height: 96))
        XCTAssertEqual(plan.frames.map(\.minY), [0, 52])
        XCTAssertEqual(plan.frames.last?.maxY, plan.size.height)
    }

    func testMeasurementDoesNotShrinkTheProposedWidth() {
        let plan = WrappingFlowPlan(sizes: [CGSize(width: 210.333333333, height: 44)],
                                    width: 350, spacing: 8)
        XCTAssertEqual(plan.size.width, 350, "Placement must use the width that was measured")
        XCTAssertEqual(plan.frames[0].width, 210.333333333)
    }

    func testTrailingImagesAlignToTheRightOnEachRowWithoutReordering() {
        let sizes = Array(repeating: CGSize(width: 104, height: 104), count: 3)
        let plan = WrappingFlowPlan(sizes: sizes, width: 300, spacing: 8, trailing: true)
        XCTAssertEqual(plan.size, CGSize(width: 300, height: 216))
        XCTAssertEqual(plan.frames, [
            CGRect(x: 84, y: 0, width: 104, height: 104),
            CGRect(x: 196, y: 0, width: 104, height: 104),
            CGRect(x: 196, y: 112, width: 104, height: 104)
        ])
    }

    func testPlacementCoordinatesDoNotDependOnTheParentsFractionalOrigin() {
        let widths: [CGFloat] = [133.33333333333334, 133.66666666666666]
        let plan = WrappingFlowPlan(sizes: widths.map { CGSize(width: $0, height: 44) },
                                    width: 275, spacing: 8)
        XCTAssertEqual(plan.size.height, 44)
        for origin: CGFloat in [0, 17.333333333333332, 22.666666666666668] {
            let placed = plan.frames.map { $0.offsetBy(dx: origin, dy: 100) }
            XCTAssertEqual(placed.last!.maxY, 100 + plan.size.height)
            XCTAssertEqual(placed.last!.minY, placed.first!.minY,
                           "An exact-fit row must not wrap because its parent has a fractional origin")
        }
    }

    func testMixedHeightsAndLongLabelsFitWithinReportedHeight() {
        let plan = WrappingFlowPlan(sizes: [CGSize(width: 120, height: 60), CGSize(width: 160, height: 44),
                                          CGSize(width: 900, height: 80)], width: 320, spacing: 8)
        XCTAssertEqual(plan.size.height, 148)
        XCTAssertEqual(plan.frames[2], CGRect(x: 0, y: 68, width: 320, height: 80))
        XCTAssertTrue(plan.frames.allSatisfy { $0.maxY <= plan.size.height && $0.maxX <= plan.size.width })
    }

    func testEmptyAndUnconstrainedLayoutsHaveFiniteSizes() {
        XCTAssertEqual(WrappingFlowPlan(sizes: [], width: 300, spacing: 8).size, CGSize(width: 300, height: 0))
        let plan = WrappingFlowPlan(sizes: [CGSize(width: 100, height: 44), CGSize(width: 120, height: 44)],
                                    width: nil, spacing: 8)
        XCTAssertEqual(plan.size, CGSize(width: 228, height: 44))
    }
}
