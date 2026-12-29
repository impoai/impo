import Foundation
import XCTest
@testable import InstantClient

final class PlanTests: XCTestCase {
    func testProfileDecodesPlanAndTreatsMissingPlanAsUnknown() throws {
        let pro = """
        {"accountId":"7f3c0e2a-1111-4222-8333-944445555666","mode":"Power","onboarded":true,"plan":{"tier":"pro","expiresAt":"2026-11-15T23:10:00.000Z","willRenew":true,"store":"apple","environment":"Sandbox"}}
        """
        let profile = try JSONDecoder().decode(AccountProfile.self, from: Data(pro.utf8))
        XCTAssertEqual(profile.plan?.isPro, true)
        XCTAssertEqual(profile.plan?.willRenew, true)
        XCTAssertEqual(profile.plan?.expiresAt, AccountPlan.date("2026-11-15T23:10:00.000Z"))
        XCTAssertEqual(profile.plan?.expiresAt, ISO8601DateFormatter().date(from: "2026-11-15T23:10:00Z"))
        XCTAssertEqual(profile.accountId, "7f3c0e2a-1111-4222-8333-944445555666")
        let free = try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":false,"mode":"Balanced","plan":{"tier":"free"}}"#.utf8))
        XCTAssertEqual(free.plan?.isPro, false)
        XCTAssertNil(free.plan?.expiresAt)
        let legacy = try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true}"#.utf8))
        XCTAssertNil(legacy.plan); XCTAssertNil(legacy.accountId)
        let response = try JSONDecoder().decode(PlanResponse.self, from: Data(#"{"plan":{"tier":"pro","expiresAt":"2026-11-15T23:10:00Z"}}"#.utf8))
        XCTAssertNotNil(response.plan.expiresAt)
    }

    func testAPlanThatChargesTwiceNamesTheOtherStores() throws {
        func plan(_ json: String) throws -> AccountPlan { try JSONDecoder().decode(PlanResponse.self, from: Data(json.utf8)).plan }
        let twice = try plan(#"{"plan":{"tier":"pro","store":"apple","duplicate":true,"duplicateStores":["google","stripe"]}}"#)
        XCTAssertEqual(twice.otherStores, ["google", "stripe"])
        XCTAssertEqual(twice.store, "apple")
        XCTAssertEqual(try plan(#"{"plan":{"tier":"pro","duplicate":true}}"#).otherStores, [])
        XCTAssertNil(try plan(#"{"plan":{"tier":"pro","store":"apple"}}"#).otherStores)
        XCTAssertEqual(try plan(#"{"plan":{"tier":"pro","duplicate":true,"duplicateStores":"google"}}"#).otherStores, [])
        XCTAssertNil(AccountPlan(tier: "pro", duplicateStores: ["google"]).otherStores)
        XCTAssertNil(AccountPlan(tier: "free", duplicate: true, duplicateStores: ["google"]).otherStores)
    }

    func testModelsDecodeMakersAndPowerDefaultWithoutOverridingBalanced() throws {
        let models = try JSONDecoder().decode(ModelCatalog.self, from: Data(#"{"power":[{"id":"sonnet","name":"Sonnet","maker":"anthropic"}],"catalog":[{"id":"sonnet","name":"Sonnet","maker":"anthropic"},{"id":"sol","name":"Sol","maker":"openai"}]}"#.utf8))
        XCTAssertEqual(models.selectedID(nil), "sonnet")
        XCTAssertEqual(models.selectedID("sol"), "sol")
        XCTAssertEqual(models.summary(mode: "Balanced", model: "sol"), "Balanced")
        XCTAssertEqual(models.summary(mode: "Power", model: nil), "Power · Sonnet")
        XCTAssertEqual(models.summary(mode: "Power", model: "sol"), "Power · Sol")
        XCTAssertEqual(models.power.first?.makerName, "Anthropic")
        XCTAssertEqual(AgentModelChoice(id: "future", name: "Future", maker: "future").makerName, "Other")
        XCTAssertNil(try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true,"model":null}"#.utf8)).model)
        XCTAssertEqual(try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true,"model":"sol"}"#.utf8)).model, "sol")
    }
}
