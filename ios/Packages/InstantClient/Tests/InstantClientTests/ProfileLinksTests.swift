import Foundation
import XCTest
@testable import InstantClient

final class ProfileLinksTests: XCTestCase {
    func testRequiredAccountNameDistinguishesMissingFromUnknown() {
        XCTAssertFalse(AccountNameRules.needsName(nil))
        XCTAssertTrue(AccountNameRules.needsName(""))
        XCTAssertTrue(AccountNameRules.needsName("  \n"))
        XCTAssertFalse(AccountNameRules.needsName(" Ada "))
    }

    func testAccountNameValidationUsesTheProfileLimit() {
        XCTAssertEqual(AccountNameRules.validName(" Ada Lin \n"), "Ada Lin")
        XCTAssertNil(AccountNameRules.validName("  \t"))
        XCTAssertNil(AccountNameRules.validName("Ada\u{0}Lin"))
        XCTAssertNotNil(AccountNameRules.validName(String(repeating: "🦊", count: 50)))
        XCTAssertNil(AccountNameRules.validName(String(repeating: "🦊", count: 51)))
        XCTAssertEqual(AccountNameRules.signInName(first: " Ada ", last: " Lin "), "Ada Lin")
        XCTAssertEqual(AccountNameRules.signInName(first: nil, last: " Lin "), "Lin")
        XCTAssertEqual(AccountNameRules.signInName(first: nil, last: nil), "")
        XCTAssertEqual(AccountNameRules.signInName(first: String(repeating: "🦊", count: 51), last: nil).utf16.count, 100)
    }

    func testCustomInstructionsDistinguishMissingEmptyAndMultilineValues() throws {
        for value in ["", "Lead with the conclusion.\nState uncertainty.", "🙂"] {
            let data = try JSONSerialization.data(withJSONObject: ["onboarded": true, "customInstructions": value])
            XCTAssertEqual(try JSONDecoder().decode(AccountProfile.self, from: data).customInstructions, value)
        }
        XCTAssertNil(try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true}"#.utf8)).customInstructions)
    }
    func testProfileDecodesLinksAndOlderServersLeaveThemUnknown() throws {
        let current = try JSONDecoder().decode(AccountProfile.self, from: Data(#"""
        {"onboarded":true,"languages":[],"links":{"github":"octocat","website":"https://octo.dev"}}
        """#.utf8))
        XCTAssertEqual(current.links, ProfileLinks(github: "octocat", website: "https://octo.dev"))
        XCTAssertEqual(current.links?.filled, [.github, .website])
        XCTAssertEqual(current.links?.url(for: .github)?.absoluteString, "https://github.com/octocat")
        XCTAssertNil(current.links?.url(for: .phone))
        let empty = try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true,"links":{}}"#.utf8))
        XCTAssertEqual(empty.links?.isEmpty, true)
        let legacy = try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true}"#.utf8))
        XCTAssertNil(legacy.links)
    }

    func testLinksPatchSendsEveryKindSoClearedFieldsClearOnTheServer() throws {
        var links = ProfileLinks()
        links[.x] = "  @jack "
        links[.phone] = "   "
        XCTAssertEqual(links.x, "@jack")
        XCTAssertNil(links.phone)
        guard case .object(let body) = links.json else { return XCTFail("object body") }
        XCTAssertEqual(body["x"], .string("@jack"))
        XCTAssertEqual(body["github"], .null)
        XCTAssertEqual(Set(body.keys), Set(ProfileLinks.Kind.allCases.map(\.rawValue)))
        XCTAssertEqual(ProfileLinks.Kind.allCases.map(\.title), ["GitHub", "X", "LinkedIn", "Instagram", "Website", "Phone"])
    }

    func testResearchDecodesEveryStatusWithDefaults() throws {
        let completed = try JSONDecoder().decode(ProfileResearch.self, from: Data(#"""
        {"status":"completed","found":true,"headline":"You build tools","summary":"You maintain a CLI.","facts":[{"text":"Maintains a CLI","source":"https://github.com/x"}],
         "suggestions":[{"title":"Plan a release","body":"Ships monthly","prompt":"Help me plan my next release."}],"sources":[{"title":"GitHub","url":"https://github.com/x"}],
         "feedPostId":"post-1","requestedAt":"2026-10-19T10:00:00.000Z","completedAt":"2026-10-19T10:03:00Z"}
        """#.utf8))
        XCTAssertEqual(completed.status, .completed)
        XCTAssertFalse(completed.inProgress)
        XCTAssertEqual(completed.suggestions.first?.prompt, "Help me plan my next release.")
        XCTAssertEqual(completed.facts.first?.source, "https://github.com/x")
        XCTAssertNotNil(completed.completedAt)
        let pending = try JSONDecoder().decode(ProfileResearch.self, from: Data(#"{"status":"pending","requestedAt":"2026-10-19T10:00:00Z"}"#.utf8))
        XCTAssertTrue(pending.inProgress); XCTAssertEqual(pending.suggestions, [])
        let none = try JSONDecoder().decode(ProfileResearch.self, from: Data(#"{"status":"none"}"#.utf8))
        XCTAssertEqual(none.status, .none)
        let unknown = try JSONDecoder().decode(ProfileResearch.self, from: Data(#"{"status":"later-kind"}"#.utf8))
        XCTAssertEqual(unknown.status, .none, "an unknown status from a newer server is not an error")
    }
}
