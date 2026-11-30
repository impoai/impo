import XCTest
@testable import InstantClient

final class ResponseOrderTests: XCTestCase {
    func testAnOlderReadAnswerIsDropped() {
        var order = ResponseOrder()
        let first = order.start(), second = order.start()
        XCTAssertTrue(order.accept(second))
        XCTAssertFalse(order.accept(first), "the read that started first answered last")
        XCTAssertTrue(order.accept(order.start()))
    }

    func testReadsStartedBeforeAConfirmedWriteAreStale() {
        var order = ResponseOrder()
        let read = order.start(), write = order.start()
        XCTAssertTrue(order.confirm(write))
        XCTAssertFalse(order.accept(read), "a read started before the write landed")
        XCTAssertTrue(order.accept(order.start()), "a read started after the write")
    }

    func testAReadStartedDuringAWriteThatAnsweredFirstDoesNotHideTheWrite() {
        var order = ResponseOrder()
        let write = order.start(), read = order.start()
        XCTAssertTrue(order.accept(read))
        XCTAssertTrue(order.confirm(write), "the write's answer is what the server holds now")
    }

    func testAnOlderWriteAnswerAfterANewerOneIsDropped() {
        var order = ResponseOrder()
        let first = order.start(), second = order.start()
        XCTAssertTrue(order.confirm(second))
        XCTAssertFalse(order.confirm(first), "hide S1 then S2: S1's answer was computed before S2 was hidden")
        let a = order.start(), b = order.start()
        XCTAssertTrue(order.confirm(a))
        XCTAssertTrue(order.confirm(b), "in order, both apply")
    }

    func testFenceMakesEveryStartedRequestStale() {
        var order = ResponseOrder()
        let read = order.start()
        order.fence()
        XCTAssertFalse(order.accept(read))
        XCTAssertTrue(order.accept(order.start()))
    }
}
