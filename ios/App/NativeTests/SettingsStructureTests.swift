import XCTest
import InstantClient
@testable import Instant

@MainActor final class SettingsStructureTests: XCTestCase {
    func testSpaceHeadersAndFootersNeverDescribeTheWrongOwner() {
        XCTAssertEqual(SettingsText.spaceHeader(family: nil), "Your space")
        XCTAssertEqual(SettingsText.spaceHeader(family: "The Smiths"), "Group space · The Smiths")
        XCTAssertEqual(SettingsText.spaceFooter(family: nil, members: 9), "Only you see and change these. Switch spaces in the sidebar.")
        XCTAssertEqual(SettingsText.spaceFooter(family: "The Smiths", members: nil), "Everyone in The Smiths sees and changes these.")
        XCTAssertEqual(SettingsText.spaceFooter(family: "The Smiths", members: 3), "Everyone in The Smiths (3 people) sees and changes these.")
    }
    func testAccountPlanUsesThePersonWhilePowerUsesTheOpenSpace() {
        let personal = AccountPlan(tier: "free"), family = AccountPlan(tier: "pro")
        XCTAssertFalse(ProPaywallReason.plan.displayedPlan(personal: personal, space: family)?.isPro ?? true)
        XCTAssertTrue(ProPaywallReason.power.displayedPlan(personal: personal, space: family)?.isPro ?? false)
        XCTAssertTrue(ProPaywallReason.rewind.displayedPlan(personal: personal, space: family)?.isPro ?? false)
    }
    func testDeviceGroupsMatchTheirDevice() {
        XCTAssertEqual(SettingsText.device(isPad: false), "This iPhone")
        XCTAssertEqual(SettingsText.device(isPad: true), "This iPad")
        XCTAssertEqual(SettingsText.deviceFooter("This iPhone"), "Only this iPhone.")
        XCTAssertEqual(SettingsText.deviceFooter("This iPad"), "Only this iPad.")
    }
    func testCountsDistinguishEmptyFromUnavailable() {
        XCTAssertEqual(SettingsText.memoryCount(nil), "Unavailable")
        XCTAssertEqual(SettingsText.memoryCount(0), "No memories")
        XCTAssertEqual(SettingsText.memoryCount(1), "1 memory")
        XCTAssertEqual(SettingsText.memoryCount(12), "12 memories")
        XCTAssertEqual(SettingsText.count(nil), "Unavailable")
        XCTAssertEqual(SettingsText.count(0), "None")
        XCTAssertEqual(SettingsText.count(4), "4")
    }
    func testUsageShowsOnlyThePercentAndWhenItResets() {
        XCTAssertEqual(SettingsText.usage(nil, loading: true), "Loading…")
        XCTAssertEqual(SettingsText.usage(nil, loading: false), "Unavailable")
        XCTAssertEqual(SettingsText.usage(SpaceUsage(percent: 0, resetsAt: "2026-11-30T00:00:00.000Z"), loading: true), "0% used")
        XCTAssertEqual(SettingsText.usage(SpaceUsage(percent: 37, resetsAt: "2026-11-30T00:00:00.000Z"), loading: false), "37% used")
        let utc = TimeZone(identifier: "UTC")!, english = Locale(identifier: "en_US")
        XCTAssertEqual(SettingsText.usageResets("2026-11-30T00:00:00.000Z", timeZone: utc, locale: english)?.replacingOccurrences(of: "\u{202F}", with: " "), "Resets Monday 12:00 AM")
        XCTAssertEqual(SettingsText.usageResets("2026-11-29T16:00:00Z", timeZone: TimeZone(identifier: "Asia/Shanghai")!, locale: english)?.replacingOccurrences(of: "\u{202F}", with: " "), "Resets Monday 12:00 AM")
        XCTAssertNil(SettingsText.usageResets("next week", timeZone: utc, locale: english))
        XCTAssertEqual(SettingsText.usageFooter(pro: true), "Your Personal space and every group you own share the same subscription and weekly usage allowance.")
        XCTAssertEqual(SettingsText.usageFooter(pro: false), "Your Personal space and every group you own share the same subscription and weekly usage allowance. Impo Pro includes more every week.")
    }
    func testNotificationSummaryUsesOnlyVisibleCategoriesAndSystemPermission() {
        XCTAssertEqual(SettingsText.notifications(nil, family: false, allowed: false, device: "This iPhone"), "Off on this iPhone")
        XCTAssertEqual(SettingsText.notifications(nil, family: false, allowed: true, device: "This iPhone"), "Loading…")
        var preferences = NotificationPreferences()
        preferences.family = false
        XCTAssertEqual(SettingsText.notifications(preferences, family: false, allowed: true, device: "This iPhone"), "All on")
        XCTAssertEqual(SettingsText.notifications(preferences, family: true, allowed: true, device: "This iPhone"), "Some off")
        XCTAssertEqual(SettingsText.notifications(preferences, family: true, allowed: false, device: "This iPad"), "Off on this iPad")
        XCTAssertEqual(SettingsText.notifications(preferences, family: false, allowed: nil, device: "This iPhone"), "Loading…")
        for category in NotificationCategory.allCases { preferences[category] = false }
        XCTAssertEqual(SettingsText.notifications(preferences, family: false, allowed: true, device: "This iPhone"), "All off")
    }
    func testPublicProfileLinksArePersonalOnlyAndMemoryNameIsStable() {
        XCTAssertTrue(SettingsText.showsPublicLinks(family: false))
        XCTAssertFalse(SettingsText.showsPublicLinks(family: true))
        XCTAssertFalse(SettingsText.showsDebug(enabled: false))
        XCTAssertTrue(SettingsText.showsDebug(enabled: true))
        XCTAssertEqual(SettingsText.agent(family: nil), "Agent")
        XCTAssertEqual(SettingsText.agent(family: "The Smiths"), "Agent")
        XCTAssertEqual(SettingsText.about(family: nil), "Memory")
        XCTAssertEqual(SettingsText.about(family: "The Smiths"), "Memory")
        XCTAssertEqual(AboutYouView.Tab.allCases.map(\.rawValue), ["overview", "memories"])
        XCTAssertEqual(SettingsText.originLabel(origin: "profile", label: "About you"), "Memory")
        XCTAssertEqual(SettingsText.originLabel(origin: "rewind", label: "Rewind"), "Rewind")
    }
    func testModelSummaryKeepsBalancedFixedAndNamesTheSelectedPowerModel() {
        let models = ModelCatalog(power: [.init(id: "sonnet", name: "Sonnet", maker: "anthropic")], catalog: [.init(id: "sonnet", name: "Sonnet", maker: "anthropic"), .init(id: "sol", name: "Sol", maker: "openai")])
        XCTAssertEqual(models.summary(mode: "Balanced", model: "sol"), "Balanced")
        XCTAssertEqual(models.summary(mode: "Power", model: nil), "Power · Sonnet")
        XCTAssertEqual(models.summary(mode: "Power", model: "sol"), "Power · Sol")
    }
}
