import Foundation
import XCTest
@testable import InstantClient

final class MemberMentionsTests: XCTestCase {
    private static let fixture = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().appendingPathComponent("../../../../../contracts/fixtures/main-chat-mentions.json").standardized

    func testEveryFixtureCase() throws {
        let root = try JSONSerialization.jsonObject(with: Data(contentsOf: Self.fixture)) as! [String: Any]
        let members = root["members"] as! [String]
        let choices = root["choices"] as! [[String: Any]]
        let ranges = root["ranges"] as! [[String: Any]]
        let sent = root["sent"] as! [[String: Any]]
        XCTAssertFalse(choices.isEmpty || ranges.isEmpty || sent.isEmpty)
        for item in choices {
            let query = item["query"] as! String
            XCTAssertEqual(MainChatMentions.memberChoices(members, query: query) { $0 }, item["expect"] as! [String], "choices for \"\(query)\"")
        }
        for item in ranges {
            let text = item["text"] as! String
            let found = MainChatMentions.mentionRanges(text, names: item["names"] as! [String]).map { [$0.start, $0.end] }
            XCTAssertEqual(found, item["expect"] as! [[Int]], "ranges in \"\(text)\"")
        }
        for item in sent {
            let text = item["text"] as! String
            let picked = (item["picked"] as! [[String: String]]).map { MemberMention(userId: $0["userId"]!, name: $0["name"]!) }
            XCTAssertEqual(MainChatMentions.sentMentions(text, picked: picked), item["expect"] as! [String], "sent from \"\(text)\"")
        }
    }

    func testARangeIsAnNSRangeOfTheText() throws {
        let text = "😀@Bob!"
        let range = try XCTUnwrap(MainChatMentions.mentionRanges(text, names: ["Bob"]).first)
        XCTAssertEqual((text as NSString).substring(with: range.range), "@Bob")
    }

    func testAMessageDecodesItsMentionsAndOlderOnesHaveNone() throws {
        let message = try JSONDecoder().decode(ConversationMessage.self, from: Data(#"""
        {"id":"m1","role":"user","sequence":3,"text":"@Ana @Lee hi","status":"completed",
         "mentions":[{"userId":"a","name":"Ana","self":false},{"userId":"l","name":"Lee","self":true}]}
        """#.utf8))
        XCTAssertEqual(message.mentions, [MessageMention(userId: "a", name: "Ana", isSelf: false), MessageMention(userId: "l", name: "Lee", isSelf: true)])
        XCTAssertEqual(StoreMessage(message).mentions, message.mentions)
        let older = try JSONDecoder().decode(ConversationMessage.self, from: Data(#"""
        {"id":"m2","role":"user","sequence":4,"text":"@Ana hi","status":"completed"}
        """#.utf8))
        XCTAssertEqual(older.mentions, [], "a message from before mentions shows its text as written")
    }

    func testLongPressingAPictureAddsTheName() {
        XCTAssertEqual(MainChatMentions.inserting("", name: "Ana"), "@Ana ")
        XCTAssertEqual(MainChatMentions.inserting("hi", name: "Ana"), "hi @Ana ")
        XCTAssertEqual(MainChatMentions.inserting("hi ", name: "Ana"), "hi @Ana ")
        XCTAssertEqual(MainChatMentions.inserting("hi @", name: "Ana"), "hi @Ana ", "a lone @ becomes the mention")
        XCTAssertEqual(MainChatMentions.inserting("@Lee", name: "Ana"), "@Lee @Ana ", "a finished name stays")
    }

    func testTheMentionedButtonLeadsToTheOldestUnseenMention() {
        struct Row { let id: String; let sequence: Int?; let me: Bool }
        let rows = [Row(id: "a", sequence: 4, me: true), Row(id: "b", sequence: 6, me: false), Row(id: "c", sequence: 7, me: true),
                    Row(id: "d", sequence: 9, me: true), Row(id: "e", sequence: nil, me: true)]
        func target(_ lastRead: Int?, seen: Set<String> = []) -> String? {
            MainChatMentions.unreadMention(rows, lastRead: lastRead, seen: seen, id: \.id, sequence: \.sequence, mentionsReader: \.me)?.id
        }
        XCTAssertEqual(target(5), "c", "read messages and messages that do not mention the reader are skipped")
        XCTAssertEqual(target(5, seen: ["c"]), "d", "a mention once on screen is done")
        XCTAssertNil(target(5, seen: ["c", "d"]))
        XCTAssertNil(target(.max), "nothing was unread when the chat opened")
        XCTAssertNil(target(nil), "the read position is not known yet")
    }

    func testARowShowsAMentionFirstThenItsDraft() {
        XCTAssertEqual(GroupRowPreview.of(mentioned: true, draft: "see you"), .mentioned)
        XCTAssertEqual(GroupRowPreview.of(mentioned: false, draft: "\n  see you\nlater"), .draft("see you"))
        XCTAssertEqual(GroupRowPreview.of(mentioned: false, draft: " \n "), .message, "an empty draft is no draft")
        XCTAssertEqual(GroupRowPreview.of(mentioned: false, draft: nil), .message)
    }
}
