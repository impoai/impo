import XCTest
import UIKit
import SwiftUI
import InstantClient
@testable import Instant
@testable import ResponseText

@MainActor final class MemberMentionTests: XCTestCase {
    func testTheMentionListHoldsImpoThenMembersThenGadgets() throws {
        let odie = try JSONDecoder().decode(Gadget.self, from: Data(#"{"pairingId":"p-1","nodeId":"","name":"odie","online":true}"#.utf8))
        let members = [FamilyPerson(userId: "u-ana", name: "Ana Lee"), FamilyPerson(userId: "u-wang", name: "王芳"), FamilyPerson(userId: "u-dan", name: "Dan Ana")]
        let all = ComposerMention.choices(agent: "impo", gadgets: [odie], family: true, query: "", members: members)
        XCTAssertEqual(all.map(\.name), ["impo", "Ana Lee", "王芳", "Dan Ana", "odie"])
        XCTAssertEqual(all.map(\.detail), ["Agent", "Member", "Member", "Member", "Group gadget"])
        XCTAssertEqual(all.compactMap(\.member), [MemberMention(userId: "u-ana", name: "Ana Lee"), MemberMention(userId: "u-wang", name: "王芳"),
                                                  MemberMention(userId: "u-dan", name: "Dan Ana")])
        XCTAssertEqual(ComposerMention.choices(agent: "impo", gadgets: [odie], family: true, query: "an", members: members).map(\.name), ["Ana Lee", "Dan Ana"])
        XCTAssertEqual(ComposerMention.choices(agent: "impo", gadgets: [odie], family: true, query: "王", members: members).map(\.name), ["王芳"])
        let many = (1...9).map { FamilyPerson(userId: "u-\($0)", name: "Member \($0)") }
        XCTAssertEqual(ComposerMention.choices(agent: "impo", gadgets: [], family: true, query: "", members: many).count, 10, "the menu scrolls instead of cutting off")
        let kept = try JSONDecoder().decode(ComposerMention.self, from: Data(#"{"name":"odie","detail":"Group gadget","target":{"pairingId":"p-1","scope":"family"}}"#.utf8))
        XCTAssertNil(kept.member, "a draft kept before members decodes as before")
    }

    func testHoldingAPictureKeepsTheKeyboardItOpens() {
        XCTAssertTrue(ConversationTapToClose.isTap(heldFor: 0.1))
        XCTAssertFalse(ConversationTapToClose.isTap(heldFor: MentionMemberAction.hold), "lifting the finger after the hold must not close the composer")
    }

    func testMentionsDrawStrongAndReadAsTyped() {
        let config = MarkdownStyleConfig.resolve(layers: [.default, PlainMarkdown.theme(size: 14, lineHeight: 22, color: .primary, mention: .green)],
                                                 traitCollection: .current)
        let cases: [(text: String, names: [String], strong: [String])] = [
            ("@王芳 明天带一下计时器", ["王芳"], ["@王芳"]),
            ("好的@王芳明天见", ["王芳"], ["@王芳"]),
            ("@王芳@李雷 hi", ["王芳", "李雷"], ["@王芳", "@李雷"]),
            ("Hi @Ana, see https://impo.ai/@Ana", ["Ana"], ["@Ana"]),
            ("😀@Bob!", ["Bob"], ["@Bob"]),
            ("**not bold** @Bob", ["Bob"], ["@Bob"]),
        ]
        for item in cases {
            let ranges = MainChatMentions.mentionRanges(item.text, names: item.names)
            let source = PlainMarkdown.linked(item.text, links: MessageLinks.find(item.text), mentions: ranges)
            let rendered = MarkdownRenderer.render(source, config: config, flags: PlainMarkdown.flags)
            XCTAssertEqual(rendered.string.replacingOccurrences(of: "\u{200A}", with: ""), item.text, item.text)
            var strong: [String] = []
            rendered.enumerateAttribute(MarkdownAttribute.strong, in: NSRange(location: 0, length: rendered.length)) { value, range, _ in
                if (value as? Bool) == true { strong.append((rendered.string as NSString).substring(with: range)) }
            }
            XCTAssertEqual(strong, item.strong, item.text)
        }
    }
}
