import XCTest
import UIKit
@testable import Instant
@testable import ImpoMarkdown

@MainActor final class MessageFeedbackMenuTests: XCTestCase {
    func testFailureKeepsRetryIdentityAndNeverShowsUnconfirmedFeedback() async throws {
        let textView = ResponseMarkdownTextView()
        textView.setMarkdownAttributedText(MarkdownRenderer.renderLaTeX("First paragraph.\n\n## Second paragraph\n\nMore context.", config: .baseline()))
        var received: [String] = []
        var finished: [String] = []
        let menu = ResponseActionsOverlay(textView: textView, actions: MarkdownMessageActions(reply: {}, loadFeedback: { nil }, submitFeedback: { rating, id in
            received.append(id)
            if received.count == 1 { throw NSError(domain: "Synthetic feedback outage", code: 503) }
            return rating
        }), sourceRect: .zero)
        menu.requestID = { _ in "same-logical-request" }
        menu.completedRequest = { finished.append($0) }
        menu.loadViewIfNeeded()
        menu.view.frame = CGRect(x: 0, y: 0, width: 320, height: 640)
        menu.view.layoutIfNeeded()
        func descendants(_ view: UIView) -> [UIView] { [view] + view.subviews.flatMap(descendants) }
        let good = try XCTUnwrap(descendants(menu.view).first { $0.accessibilityIdentifier == "message.feedback.positive" } as? UIButton)
        let label = try XCTUnwrap(descendants(menu.view).first { $0.accessibilityIdentifier == "message.feedback.status" } as? UILabel)
        for _ in 0..<100 where !good.isEnabled { try await Task.sleep(for: .milliseconds(10)) }
        good.sendActions(for: .touchUpInside)
        for _ in 0..<100 where !good.isEnabled { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertTrue(label.text?.contains("Could not save") == true)
        XCTAssertFalse(good.isSelected)
        XCTAssertTrue(finished.isEmpty)
        good.sendActions(for: .touchUpInside)
        for _ in 0..<100 where !good.isEnabled { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertEqual(received, ["same-logical-request", "same-logical-request"])
        XCTAssertEqual(finished, ["positive"])
        XCTAssertTrue(good.isSelected)
        XCTAssertEqual(label.text, "Feedback saved")
    }
}
