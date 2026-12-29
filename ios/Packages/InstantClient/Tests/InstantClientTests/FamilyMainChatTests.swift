import Foundation
import XCTest
@testable import InstantClient

final class FamilyMainChatTests: XCTestCase {
    func testAgentMentionMatchesTheServerRule() {
        XCTAssertEqual(MainChatMentions.agentName, "impo")
        for text in ["@impo check this", "Hey (@IMPO), how is it?", "请@ENO帮我看看。", "line one\n@eno"] {
            XCTAssertTrue(MainChatMentions.mentionsAgent(text), text)
        }
        for text in ["impo can check this", "a@impo.com", "@imposter", "@eno-lamp", "> @impo said this\nthanks all"] {
            XCTAssertFalse(MainChatMentions.mentionsAgent(text), text)
        }
    }

    func testMentionQueryAndCompletion() {
        XCTAssertEqual(MainChatMentions.query(in: "@"), "")
        XCTAssertEqual(MainChatMentions.query(in: "dinner? @im"), "im")
        XCTAssertEqual(MainChatMentions.query(in: "请@"), "")
        XCTAssertNil(MainChatMentions.query(in: "mail a@b"))
        XCTAssertNil(MainChatMentions.query(in: "@impo hello"))
        XCTAssertNil(MainChatMentions.query(in: "no mention"))
        XCTAssertEqual(MainChatMentions.completing("dinner? @im", with: "impo"), "dinner? @impo ")
        XCTAssertEqual(MainChatMentions.completing("@", with: "Desk Lamp"), "@Desk Lamp ")
        XCTAssertEqual(MainChatMentions.completing("no mention", with: "impo"), "no mention")
    }

    func testLegacyMentionInsertionPreservesTheDraft() {
        for (draft, name, expected) in [
            ("", "impo", "@impo "),
            ("Dinner at seven", "impo", "Dinner at seven @impo "),
            ("Dinner at seven\n", "impo", "Dinner at seven\n@impo "),
            ("Dinner? @", "impo", "Dinner? @impo "),
            ("Dinner? @@", "impo", "Dinner? @@ @impo "),
            ("@Desk Lamp ", "impo", "@Desk Lamp @impo "),
            ("@Desk", "impo", "@Desk @impo "),
            ("@ENO", "impo", "@ENO "),
            ("Dinner? @impo\n", "impo", "Dinner? @impo\n"),
            ("@ENO Check this", "impo", "@ENO Check this"),
            ("> @impo said this", "ENO", "> @impo said this\n@ENO ")
        ] {
            let result = MainChatMentions.appendingAgent(to: draft, name: name)
            XCTAssertEqual(result, expected)
            XCTAssertTrue(MainChatMentions.mentionsAgent(result))
            XCTAssertEqual(MainChatMentions.appendingAgent(to: result, name: name), result)
        }
    }

    func testExplicitGroupAgentRoutePersistsAndPreservesTheText() throws {
        let route = try JSONDecoder().decode(MainChatRoute.self, from: JSONEncoder().encode(MainChatRoute.familyAskAgent))
        let fields: [String: JSONValue] = ["text": .string("Can you check Friday?")]
        XCTAssertTrue(route.isFamilyAgent)
        XCTAssertEqual(route.messageBody(fields), .object(fields.merging(["addressedTo": .string("agent")]) { _, value in value }))
        XCTAssertEqual(MainChatRoute.familyAgent.messageBody(fields), .object(fields))
        XCTAssertEqual(MainChatRoute.agent.messageBody(fields), .object(fields))
    }

    func testProfileCarriesThePreviewOnlyWhenTheServerSaysSo() throws {
        let preview = try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true,"assistantName":"ENO","familyChat":true}"#.utf8))
        XCTAssertTrue(preview.familyChat)
        XCTAssertEqual(preview.assistantName, "ENO")
        let older = try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true}"#.utf8))
        XCTAssertFalse(older.familyChat)
    }

    func testFamilyChatReceiptAndGadgetTarget() throws {
        let receipt = try JSONDecoder().decode(FamilyChatReceipt.self, from: Data(#"{"messageId":"m-1","sequence":12,"text":"dinner at 7"}"#.utf8))
        XCTAssertEqual(receipt, FamilyChatReceipt(messageId: "m-1", sequence: 12, text: "dinner at 7"))
        XCTAssertEqual(GadgetMentionTarget(pairingId: "p-1", scope: "family").json,
                       .object(["pairingId": .string("p-1"), "scope": .string("family")]))
    }
}
