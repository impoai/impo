import Foundation
import XCTest
@testable import InstantClient

/// contracts/family.md, rules 8 to 10: the shared cases every client runs.
final class GroupUsageTests: XCTestCase {
    private struct Cases: Decodable {
        struct Action: Decodable { let name: String; let spent: SpentUsage; let personal: Bool; let group: Bool }
        let actions: [Action]
        struct Header: Decodable { let name: String; let usage: SpaceUsage?; let now: String; let light: Bool }
        struct Receipt: Decodable {
            let name: String; let usage: SpaceUsage?; let spent: SpentUsage?; let shownFor: String?; let now: String; let read: Bool; let note: Bool
        }
        struct Note: Decodable { let name: String; let resetsAt: String; let usage: SpaceUsage?; let readAfter: Bool; let now: String; let shows: Bool }
        struct Link: Decodable { let name: String; let mine: MyBoosts?; let resetsAt: String; let now: String; let link: Bool }
        struct Effect: Decodable { let name: String; let usage: SpaceUsage; let now: String; let why: String?; let effect: Box?; let main: Bool? }
        struct Box: Decodable {
            struct First: Decodable { let times: Double; let power: String }
            let kind: String; let what: String?; let left: Int?; let minutes: Int?; let needed: Int?; let powerOnly: Bool?
            let times: Double?; let power: String?; let first: First?
        }
        struct Answer: Decodable { let name: String; let status: Int; let code: String?; let ownBefore: Int; let ownAfter: Int?; let result: String }
        let header: [Header]; let receipt: [Receipt]; let note: [Note]; let link: [Link]; let effect: [Effect]; let answer: [Answer]
    }

    private func cases() throws -> Cases {
        let file = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("../../../../../contracts/fixtures/group-usage.json").standardized
        return try JSONDecoder().decode(Cases.self, from: Data(contentsOf: file))
    }

    private func at(_ value: String) throws -> Date { try XCTUnwrap(GroupUsageRules.date(value), value) }

    func testReceiptActionsStayInTheirSpace() throws {
        for c in try cases().actions {
            XCTAssertEqual(c.spent.applies(inGroup: false), c.personal, c.name)
            XCTAssertEqual(c.spent.applies(inGroup: true), c.group, c.name)
        }
    }

    func testTheHeaderAndTheReceiptFollowTheLastAnswer() throws {
        let cases = try cases()
        for c in cases.header { XCTAssertEqual(GroupUsageRules.lightMode(c.usage, now: try at(c.now)), c.light, c.name) }
        for c in cases.receipt {
            XCTAssertEqual(GroupUsageRules.receiptCallsForRead(c.usage, spent: c.spent, now: try at(c.now)), c.read, c.name)
            XCTAssertEqual(GroupUsageRules.noteDue(c.spent, shownFor: c.shownFor, now: try at(c.now)), c.note, c.name)
        }
    }

    func testTheNoteEndsWithTheLimitAndLinksOnlyWhenABoostCanHelp() throws {
        let cases = try cases()
        for c in cases.note {
            XCTAssertEqual(GroupUsageRules.noteShows(resetsAt: c.resetsAt, usage: c.usage, readAfter: c.readAfter, now: try at(c.now)), c.shows, c.name)
        }
        for c in cases.link { XCTAssertEqual(GroupUsageRules.noteLinks(c.mine, resetsAt: c.resetsAt, now: try at(c.now)), c.link, c.name) }
    }

    func testTheBoostPageShowsWhatOneMoreBoostDoes() throws {
        for c in try cases().effect {
            let now = try at(c.now)
            let effect = GroupUsageRules.effect(c.usage, now: now)
            XCTAssertEqual(GroupUsageRules.why(c.usage, now: now)?.rawValue, c.why, c.name)
            XCTAssertEqual(effect, try c.effect.map(box), c.name)
            if let main = c.main { XCTAssertEqual(GroupUsageRules.boostIsMain(effect), main, c.name) }
        }
        XCTAssertTrue(GroupUsageRules.boostIsMain(nil))
    }

    func testABoostWithoutAnAnswerIsNeverCountedTwice() throws {
        for c in try cases().answer {
            XCTAssertEqual(GroupUsageRules.answer(status: c.status, code: c.code, ownBefore: c.ownBefore, ownAfter: c.ownAfter).rawValue, c.result, c.name)
        }
        XCTAssertEqual(GroupUsageRules.answer(URLError(.timedOut), ownBefore: 0, ownAfter: 1), .placed)
        XCTAssertEqual(GroupUsageRules.answer(URLError(.timedOut), ownBefore: 0, ownAfter: 0), .error)
        XCTAssertEqual(GroupUsageRules.answer(InstantClientError.unexpectedHTTPStatus(404), ownBefore: 0, ownAfter: 1), .error)
    }

    func testExpectedIsSentOnlyToAServerThatTakesIt() throws {
        let outlook = BoostOutlook(power: true, now: .init(power: true, images: true), next: .init(power: true, images: true, percent: 10, times: 1.7), needed: 0)
        XCTAssertNil(ExpectedBoosts(SpaceUsage(percent: 20, resetsAt: "2026-12-21T08:00:00.000Z", boosts: 1)))
        let expected = try XCTUnwrap(ExpectedBoosts(SpaceUsage(percent: 20, resetsAt: "2026-12-21T08:00:00.000Z", boosts: 1, boostOutlook: outlook)))
        XCTAssertEqual(expected.boosts, 1)
        XCTAssertEqual(expected.resetsAt, "2026-12-21T08:00:00.000Z")
    }

    func testAnUnknownShapeOfAnAddedFieldNeverLosesTheAnswer() throws {
        let decoder = JSONDecoder()
        let usage = try decoder.decode(SpaceUsage.self, from: Data(#"{"percent":40,"resetsAt":"2026-12-21T08:00:00.000Z","boosts":1,"boostOutlook":{"power":1}}"#.utf8))
        XCTAssertEqual(usage, SpaceUsage(percent: 40, resetsAt: "2026-12-21T08:00:00.000Z", boosts: 1))
        let receipt = try decoder.decode(MessageReceipt.self, from: Data(#"{"messageId":"m","submissionId":"s","spentUsage":"yes"}"#.utf8))
        XCTAssertEqual(receipt, MessageReceipt(messageId: "m", submissionId: "s"))
        let voice = try decoder.decode(VoiceMessageReceipt.self,
                                       from: Data(#"{"messageId":"m","submissionId":"s","text":"hi","spentUsage":{"lighterModel":true,"resetsAt":"2026-12-21T08:00:00.000Z"}}"#.utf8))
        XCTAssertEqual(voice.spentUsage, SpentUsage(lighterModel: true, resetsAt: "2026-12-21T08:00:00.000Z"))
    }

    private func box(_ value: Cases.Box) throws -> BoostEffect {
        func first(_ times: Double, _ power: String) -> FirstBoost { FirstBoost(times: times, powerChosen: power == "chosen") }
        func what() throws -> BoostEffect.Regained { try XCTUnwrap(value.what.flatMap(BoostEffect.Regained.init)) }
        switch value.kind {
        case "first": return .first(first(try XCTUnwrap(value.times), try XCTUnwrap(value.power)))
        case "available": return .available(try what(), left: try XCTUnwrap(value.left))
        case "soon": return .soon(minutes: try XCTUnwrap(value.minutes))
        case "one": return .one(try what(), left: try XCTUnwrap(value.left), first: value.first.map { first($0.times, $0.power) })
        default: return .more(try what(), needed: try XCTUnwrap(value.needed), powerOnly: try XCTUnwrap(value.powerOnly))
        }
    }
}
