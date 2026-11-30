import XCTest
import UIKit
@testable import ResponseText

/// contracts/response-math.md: every client renders the same formulas from the same sources.
@MainActor final class ResponseMathContractTests: XCTestCase {
    private struct Fixture: Decodable { let cases: [Case] }
    private struct Case: Decodable { let name: String; let source: String; let formulas: [Formula]; let text: [String] }
    private struct Formula: Decodable, Equatable { let display: Bool; let tex: String }

    private func squash(_ tex: String) -> String {
        tex.replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression).trimmingCharacters(in: .whitespaces)
    }

    func testMatchesAllSharedPlatformCases() throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "response-math", withExtension: "json"))
        let fixture = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: url))
        for test in fixture.cases {
            // The path RenderedResponse shows replies with.
            let text = MarkdownRenderer.renderLaTeX(ResponseMath(test.source).renderedMarkdown, config: .baseline())
            var formulas: [Formula] = []
            text.enumerateAttribute(.attachment, in: NSRange(location: 0, length: text.length)) { value, _, _ in
                if let math = value as? MathAttachment { formulas.append(Formula(display: math.isDisplay, tex: squash(math.latex))) }
            }
            XCTAssertEqual(formulas, test.formulas.map { Formula(display: $0.display, tex: squash($0.tex)) }, test.name)
            for expected in test.text { XCTAssertTrue(text.string.contains(expected), "\(test.name): \(text.string)") }
        }
    }
}
