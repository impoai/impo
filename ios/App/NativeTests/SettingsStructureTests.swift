import XCTest
import InstantClient
@testable import Instant

@MainActor final class SettingsStructureTests: XCTestCase {
    func testAppLanguageShowsTheResolvedLocalizationInItsOwnLanguage() {
        XCTAssertEqual(InterfaceLanguage.displayName(for: "en"), "English")
        XCTAssertEqual(InterfaceLanguage.displayName(for: "zh-Hans"), "简体中文")
        XCTAssertEqual(InterfaceLanguage.displayName(for: "zh-Hant"), "繁體中文")
        XCTAssertEqual(InterfaceLanguage.displayName(for: nil), "English")
    }

    func testSpacePageHeadersNeverDescribeTheWrongOwner() {
        XCTAssertEqual(SettingsText.spaceHeader(family: nil), "Your space")
        XCTAssertEqual(SettingsText.spaceHeader(family: "The Smiths"), "Group space · The Smiths")
    }
    func testOnlyConfirmedPersonalFreeOffersAnApplePurchase() {
        let free = AccountPlan(tier: "free")
        XCTAssertTrue(ProPaywallReason.offersApplePurchase(personal: free))
        XCTAssertFalse(ProPaywallReason.offersApplePurchase(personal: nil))
        XCTAssertTrue(ProPaywallReason.showsAppleStore(personal: nil))
        for provider in ["apple", "google", "stripe"] {
            let pro = AccountPlan(tier: "pro", store: provider)
            XCTAssertFalse(ProPaywallReason.offersApplePurchase(personal: pro))
            XCTAssertFalse(ProPaywallReason.showsAppleStore(personal: pro))
        }
    }
    func testTheBoostPaywallLeadsWithTheBoostsProIncludes() {
        XCTAssertEqual(ProPaywallReason.boost.headline, "Pro includes 2 Boosts")
        XCTAssertEqual(ProPaywallReason.power.headline, "Power mode is part of Impo Pro")
    }
    func testPersonalPurchaseResultDoesNotChangeTheOpenGroupPlan() throws {
        let suite = "SettingsStructureTests.billing.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let model = AppModel(defaults: defaults)
        model.useLiveBackend = false
        model.switchContext(to: "952b7591-8c8d-4eab-9d6d-66d19231fc9e")
        model.useLiveBackend = true
        model.backendURL = "http://127.0.0.1:39203"
        let login = try XCTUnwrap(model.listeningAuthorizationID)
        let group = AccountPlan(tier: "free")
        let purchased = AccountPlan(tier: "pro", store: "apple")
        model.applyPlan(group)
        model.applyPersonalPlan(purchased, login: login)
        XCTAssertEqual(model.personalPlan, purchased)
        XCTAssertEqual(model.plan, group)
        model.applyPersonalPlan(group, login: "previous-session")
        XCTAssertEqual(model.personalPlan, purchased)
    }
    func testDeletionUsesThePersonalBillingProvider() {
        let apple = PlanBillingProvider(AccountPlan(tier: "pro", store: "apple"))
        let play = PlanBillingProvider(AccountPlan(tier: "pro", store: "google"))
        let website = PlanBillingProvider(AccountPlan(tier: "pro", store: "stripe"))
        XCTAssertEqual(apple, .apple)
        XCTAssertTrue(apple.deletionText?.contains("App Store") == true)
        XCTAssertEqual(play, .google)
        XCTAssertTrue(play.deletionText?.contains("Google Play") == true)
        XCTAssertEqual(website, .website)
        XCTAssertTrue(website.deletionText?.contains("cancels your website subscription") == true)
        XCTAssertNil(PlanBillingProvider(AccountPlan(tier: "free")).deletionText)
        XCTAssertEqual(PlanBillingProvider(nil), .unknown)
        XCTAssertEqual(PlanBillingProvider(AccountPlan(tier: "pro")), .unknown)
        XCTAssertEqual(PlanBillingProvider(nil).deletionText, "If you have an active subscription, cancel it with your billing provider before deleting your Impo account.")
    }
    func testDeletionNamesEveryStoreThatCharges() {
        XCTAssertEqual(PlanBillingProvider.charging(nil), [.unknown])
        XCTAssertEqual(PlanBillingProvider.charging(AccountPlan(tier: "free")), [.none])
        XCTAssertEqual(PlanBillingProvider.charging(AccountPlan(tier: "pro")), [.unknown])
        XCTAssertEqual(PlanBillingProvider.charging(AccountPlan(tier: "pro", store: "stripe")), [.website])
        XCTAssertEqual(
            PlanBillingProvider.charging(AccountPlan(tier: "pro", store: "stripe", duplicate: true, duplicateStores: ["apple", "stripe"])),
            [.website, .apple])
        XCTAssertEqual(
            PlanBillingProvider.charging(AccountPlan(tier: "pro", duplicate: true, duplicateStores: ["google"])),
            [.google])
    }
    func testAPlanThatChargesTwiceNamesTheOtherStoreAndOffersTheAppStoreSheet() {
        let locale = Locale(identifier: "en_US")
        let play = AccountPlan(tier: "pro", store: "google")
        XCTAssertNil(PlanDuplicate.notice(play, locale: locale))
        XCTAssertFalse(PlanDuplicate.managesAppStore(play))
        XCTAssertTrue(PlanDuplicate.managesAppStore(AccountPlan(tier: "pro", store: "apple")))

        let unnamed = AccountPlan(tier: "pro", store: "google", duplicate: true)
        XCTAssertEqual(PlanDuplicate.notice(unnamed, locale: locale), "You are paying for Impo Pro more than once. This account has more than one active subscription. Keep one and cancel the other where you bought it.")
        XCTAssertFalse(PlanDuplicate.managesAppStore(unnamed))

        let apple = AccountPlan(tier: "pro", store: "google", duplicate: true, duplicateStores: ["apple"])
        XCTAssertEqual(PlanDuplicate.notice(apple, locale: locale), "You are paying for Impo Pro more than once. Another subscription is active on the App Store. Keep one and cancel the other where you bought it.")
        XCTAssertTrue(PlanDuplicate.managesAppStore(apple))

        let three = AccountPlan(tier: "pro", store: "apple", duplicate: true, duplicateStores: ["stripe", "google", "stripe", "future"])
        XCTAssertEqual(PlanDuplicate.others(three), [.google, .website])
        XCTAssertEqual(PlanDuplicate.notice(three, locale: locale), "You are paying for Impo Pro more than once. Another subscription is active on Google Play and the Impo website. Keep one and cancel the other where you bought it.")
        XCTAssertTrue(PlanDuplicate.managesAppStore(three))

        XCTAssertNil(PlanDuplicate.notice(AccountPlan(tier: "free", duplicate: true, duplicateStores: ["apple"]), locale: locale))
        XCTAssertFalse(PlanDuplicate.managesAppStore(AccountPlan(tier: "free", duplicate: true, duplicateStores: ["apple"])))
        XCTAssertNil(PlanDuplicate.notice(nil, locale: locale))
    }
    func testDeviceGroupsMatchTheirDevice() {
        XCTAssertEqual(SettingsText.device(isPad: false), "This iPhone")
        XCTAssertEqual(SettingsText.device(isPad: true), "This iPad")
        XCTAssertEqual(SettingsText.deviceFooter("This iPhone"), "Only this iPhone.")
        XCTAssertEqual(SettingsText.deviceFooter("This iPad"), "Only this iPad.")
    }
    func testPlanRowDistinguishesFreeAndProFromAnUnconfirmedTier() {
        XCTAssertEqual(SettingsText.planTier(AccountPlan(tier: "pro", store: "apple")), "Pro")
        XCTAssertEqual(SettingsText.planTier(AccountPlan(tier: "free")), "Free")
        XCTAssertNil(SettingsText.planTier(nil))
        XCTAssertNil(SettingsText.planTier(AccountPlan(tier: "unknown")))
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
        XCTAssertEqual(SettingsText.weekdayTime(ServerDate.parse("2026-11-30T00:00:00.000Z")!, timeZone: utc, locale: english)
            .replacingOccurrences(of: "\u{202F}", with: " "), "Monday 12:00 AM")
    }
    func testBoostStateAndBoosterLines() {
        XCTAssertEqual(BoostText.state(0), "Not boosted")
        XCTAssertEqual(BoostText.state(2), "Boosted · 2")
        XCTAssertEqual(BoostText.free(1, of: 2), "1 of 2 Boosts available")
        XCTAssertNil(BoostText.when(since: "never", endsAt: nil))
        XCTAssertTrue(BoostText.when(since: "2026-12-14T08:00:00.000Z", endsAt: nil)?.hasPrefix("Since ") == true)
        XCTAssertTrue(BoostText.when(since: "2026-12-14T08:00:00.000Z", endsAt: "2026-12-21T00:00:00.000Z")?.hasPrefix("Ends ") == true)
        XCTAssertEqual(BoostText.pictureLabel("The Smiths"), "The Smiths, Boosted")
        XCTAssertEqual(BoostText.youBoosted("The Smiths"), "You boosted The Smiths")
        XCTAssertEqual(BoostText.factLook.components(separatedBy: BoostText.zapMark),
                       ["Look for ", " on a group's picture. Tap it to see who boosted."])
    }
    func testBoostIntroShowsOncePerAccount() {
        let suite = "BoostIntroTests"
        let defaults = UserDefaults(suiteName: suite)!
        defaults.removePersistentDomain(forName: suite)
        defer { defaults.removePersistentDomain(forName: suite) }
        XCTAssertFalse(BoostIntro.shouldShow(account: nil, defaults: defaults))
        XCTAssertTrue(BoostIntro.shouldShow(account: "A1", defaults: defaults))
        BoostIntro.markSeen(account: "A1", defaults: defaults)
        XCTAssertFalse(BoostIntro.shouldShow(account: "a1", defaults: defaults))
        XCTAssertTrue(BoostIntro.shouldShow(account: "b2", defaults: defaults))
        BoostIntro.reset(defaults)
        XCTAssertTrue(BoostIntro.shouldShow(account: "A1", defaults: defaults))
    }
    func testBoostPageSaysWhatOneMoreBoostDoesAndWhyUsageStopped() {
        XCTAssertEqual(BoostText.effect(.first(FirstBoost(times: 4, powerChosen: false))).title, "The first Boost gives this group 4× its weekly allowance")
        XCTAssertEqual(BoostText.effect(.first(FirstBoost(times: 4, powerChosen: false))).details,
                       ["Your personal allowance stays the same.", "The owner or an admin can then choose Power."])
        XCTAssertEqual(BoostText.effect(.one(.images, left: 20, first: FirstBoost(times: 2.5, powerChosen: true))).details,
                       ["It also gives this group 2.5× its weekly allowance.", "Your personal allowance stays the same.",
                        "This group has chosen Power, which works while the group is Boosted."])
        XCTAssertEqual(BoostText.effect(.one(.both, left: 43, first: nil)).title, "One more Boost should restore Power and images")
        XCTAssertEqual(BoostText.effect(.one(.both, left: 43, first: nil)).details,
                       ["With one more Boost, about 57% of this week's allowance would be used."])
        XCTAssertEqual(BoostText.effect(.available(.images, left: 80)).details,
                       ["With one more Boost, about 20% of this week's allowance would be used."])
        XCTAssertEqual(BoostText.effect(.more(.power, needed: 2, powerOnly: false)).title, "It takes about 2 more Boosts to restore Power")
        XCTAssertEqual(BoostText.effect(.more(.both, needed: 2, powerOnly: true)).details, ["With one, Power works but images do not."])
        XCTAssertEqual(BoostText.effect(.soon(minutes: 12)).title, "Resets in about 12 min")
        XCTAssertEqual(BoostText.why(.lighter), BoostText.groupUsedUp)
        XCTAssertEqual(BoostText.confirmLeft(1, of: 2), "After this, 1 of 2 Boosts are available.")
    }
    func testThePrivateNoteBelongsToOneQuestionInTheOpenGroup() {
        let now = Date(), soon = now.addingTimeInterval(86_400).formatted(.iso8601)
        let spent = SpentUsage(lighterModel: true, resetsAt: soon)
        let full = SpaceUsage(percent: 100, resetsAt: soon, boosts: 0), half = SpaceUsage(percent: 50, resetsAt: soon, boosts: 1)
        let usage = GroupUsageModel()
        XCTAssertTrue(usage.asked("s1", spent: spent, shownFor: nil, scope: "a~g1", now: now), "the header does not know yet")
        XCTAssertEqual(usage.note(in: "a~g1")?.submissionID, "s1")
        XCTAssertNil(usage.note(in: "a~g2"))
        XCTAssertNil(usage.note(in: nil))
        usage.take(half, startedAt: now.addingTimeInterval(-5), scope: "a~g1")
        XCTAssertNotNil(usage.note(in: "a~g1"), "a read from before the question does not end the note")
        usage.take(full, startedAt: now.addingTimeInterval(1), scope: "a~g1")
        usage.take(half, startedAt: now.addingTimeInterval(-1), scope: "a~g1")
        XCTAssertEqual(usage.usage(in: "a~g1"), full, "an older answer never replaces a newer one")
        XCTAssertNotNil(usage.note(in: "a~g1"))
        usage.take(half, startedAt: now.addingTimeInterval(2), scope: "a~g1")
        XCTAssertNil(usage.note(in: "a~g1"))

        _ = usage.asked("s2", spent: spent, shownFor: nil, scope: "a~g1", now: now)
        _ = usage.asked("s3", spent: nil, shownFor: nil, scope: "a~g1", now: now)
        XCTAssertNil(usage.note(in: "a~g1"), "the next question ends it")
        _ = usage.asked("s4", spent: spent, shownFor: soon, scope: "a~g1", now: now)
        XCTAssertNil(usage.note(in: "a~g1"), "once a week on a device")
        _ = usage.asked("s5", spent: spent, shownFor: nil, scope: "a~g1", now: now)
        usage.close()
        XCTAssertNil(usage.note(in: "a~g1"))
        XCTAssertNil(usage.usage(in: "a~g1"))
    }
    func testTheNoteIsKeptPerAccountAndGroup() {
        let suite = "UsageNoteSeenTests"
        let defaults = UserDefaults(suiteName: suite)!
        defaults.removePersistentDomain(forName: suite)
        defer { defaults.removePersistentDomain(forName: suite) }
        UsageNoteSeen.keep("2026-12-21T08:00:00.000Z", account: "user_A1", owner: "G1", defaults: defaults)
        XCTAssertEqual(UsageNoteSeen.shownFor(account: "user_A1", owner: "g1", defaults: defaults), "2026-12-21T08:00:00.000Z")
        XCTAssertNil(UsageNoteSeen.shownFor(account: "user_a1", owner: "g1", defaults: defaults), "account ids differ by case")
        XCTAssertNil(UsageNoteSeen.shownFor(account: "user_A2", owner: "g1", defaults: defaults))
        XCTAssertNil(UsageNoteSeen.shownFor(account: "user_A1", owner: "g2", defaults: defaults))
        XCTAssertNil(UsageNoteSeen.shownFor(account: nil, owner: "g1", defaults: defaults))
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
    func testDebugValueAndMemoryNameAreStable() {
        XCTAssertEqual(SettingsText.debug(enabled: false), "Off")
        XCTAssertEqual(SettingsText.debug(enabled: true), "On")
        let sent = ReplyTrace(MessageTrace(turnId: "turn_abc", submissionId: "sub_1"))
        XCTAssertEqual([sent.text, sent.copied], ["turn_abc", "turn_abc"])
        let unsent = ReplyTrace(MessageTrace(turnId: nil, submissionId: "sub_1"))
        XCTAssertEqual([unsent.text, unsent.copied], ["Not sent to Rebyte · sub_1", "sub_1"])
        XCTAssertEqual(SettingsText.agent(family: nil), "Agent")
        XCTAssertEqual(SettingsText.agent(family: "The Smiths"), "Agent")
        XCTAssertEqual(SettingsText.about(family: nil), "Memory")
        XCTAssertEqual(SettingsText.about(family: "The Smiths"), "Memory")
        XCTAssertEqual(AboutYouView.Tab.allCases.map(\.rawValue), ["overview", "memories"])
        XCTAssertEqual(SettingsText.originLabel(origin: "profile", label: "About you"), "Memory")
        XCTAssertEqual(SettingsText.originLabel(origin: "rewind", label: "Rewind"), "Rewind")
    }
    func testModelSummaryKeepsBalancedFixedAndNamesTheSelectedPowerModel() {
        let sonnet = AgentModelChoice(id: "sonnet", name: "Sonnet", maker: "anthropic")
        let sol = AgentModelChoice(id: "sol", name: "Sol", maker: "openai")
        let catalog = ModelCatalog(power: [sonnet, sol], catalog: [])
        XCTAssertEqual(ModelCatalogPresentation.summary(mode: "Balanced", model: sol.id, availableCatalog: catalog, language: "en-US"), "Balanced")
        XCTAssertEqual(ModelCatalogPresentation.summary(mode: "Power", model: nil, availableCatalog: catalog, language: "en-US"), "Power · Sonnet")
        XCTAssertEqual(ModelCatalogPresentation.summary(mode: "Power", model: sol.id, availableCatalog: catalog, language: "en-US"), "Power · Sol")
    }

    func testChineseModelSummaryShowsOnlyTheModeWithOrWithoutACachedChoice() {
        let kimi = AgentModelChoice(id: "kimi-k3.1-pro", name: "Kimi K3.1 Pro", maker: "moonshot")
        let sol = AgentModelChoice(id: "sol", name: "Sol", maker: "openai")
        let catalog = ModelCatalog(power: [kimi], catalog: [kimi, sol], admin: true)
        for language in ["zh-CN", "zh-TW"] {
            for selected in [nil, kimi.id, sol.id] {
                XCTAssertEqual(ModelCatalogPresentation.summary(mode: "Power", model: selected, availableCatalog: catalog, language: language), "Pro")
            }
            XCTAssertEqual(ModelCatalogPresentation.summary(mode: "Power", model: nil, availableCatalog: nil, language: language), "Pro")
            XCTAssertEqual(ModelCatalogPresentation.summary(mode: "Balanced", model: sol.id, availableCatalog: catalog, language: language),
                           String(localized: "Balanced"))
        }
    }
}
