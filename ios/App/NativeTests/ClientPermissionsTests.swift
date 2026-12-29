import XCTest
import UserNotifications
import InstantClient
@testable import Instant

@MainActor final class ClientPermissionsTests: XCTestCase {
    func testNotificationsRequireAtLeastOnePresentationSurface() {
        func status(_ authorization: UNAuthorizationStatus, alerts: UNNotificationSetting = .disabled,
                    lockScreen: UNNotificationSetting = .disabled, center: UNNotificationSetting = .disabled) -> NotificationPermission {
            SystemNotificationPermission.status(authorization: authorization, alerts: alerts, lockScreen: lockScreen, center: center)
        }
        XCTAssertEqual(status(.notDetermined), .notDetermined)
        XCTAssertEqual(status(.denied), .denied)
        XCTAssertEqual(status(.authorized), .denied)
        XCTAssertEqual(status(.authorized, alerts: .enabled), .authorized)
        XCTAssertEqual(status(.authorized, lockScreen: .enabled), .authorized)
        XCTAssertEqual(status(.authorized, center: .enabled), .authorized)
        XCTAssertEqual(status(.provisional), .provisional)
    }

    private func fixture(_ notification: NotificationPermission = .notDetermined, _ location: CityPermission = .notDetermined) -> (ClientPermissions, TestNotifications, TestCity, TestContext, UserDefaults) {
        let defaults = UserDefaults(suiteName: "permissions-test-\(UUID())")!
        let notifications = TestNotifications(notification); let city = TestCity(location)
        let model = ClientPermissions(notifications: notifications, city: city, defaults: defaults)
        model.configure(scope: "account-a")
        return (model, notifications, city, TestContext(), defaults)
    }
    /// contracts/family.md, Profile: a Family's city is set by hand, so no iPhone reads its city into a Family, not even
    /// on the person's tap.
    func testAFamilyTakesNoDeviceCity() async {
        let (model, _, city, context, _) = fixture()
        context.takesDeviceCity = false
        await model.activate(context: context)
        await model.activate(context: context, forceCity: true)
        XCTAssertEqual(city.requests, []); XCTAssertEqual(context.updates, 0); XCTAssertNil(context.location)
    }
    func testFirstUseWaitsForAnExplicitLocationRequest() async {
        let (model, _, city, context, _) = fixture()
        await model.activate(context: context)
        XCTAssertEqual(city.requests, [])
        XCTAssertNil(context.location)
        await model.activate(context: context, forceCity: true)
        XCTAssertEqual(city.requests, [true]); XCTAssertEqual(context.location?.source, .device)
        await model.activate(context: context)
        XCTAssertEqual(city.requests.count, 1)
        context.location = .init(city: "Old city", country: "Country", capturedAt: "2026-01-01T00:00:00Z", source: .device)
        await model.activate(context: context, forceCity: true)
        XCTAssertEqual(city.requests, [true, false])
    }
    func testADeviceCityIsReadAgainOnlyAfterTwelveHours() async {
        let (model, _, city, context, _) = fixture(.notDetermined, .authorized)
        let hoursAgo = { (hours: Double) in ISO8601DateFormatter().string(from: Date().addingTimeInterval(-hours * 3600)) }
        context.location = .init(city: "Recent city", country: "Country", capturedAt: hoursAgo(11), source: .device)
        await model.activate(context: context)
        XCTAssertEqual(city.requests, [], "A city read 11 hours ago is not read again")
        context.location = .init(city: "Older city", country: "Country", capturedAt: hoursAgo(13), source: .device)
        await model.activate(context: context)
        XCTAssertEqual(city.requests, [false])
    }
    /// 273 on a fresh iPad: the location prompt covered "Allow AI processing?". Before AI is allowed the app asks nothing
    /// on its own: no system prompt, no manual city sheet; the person's own "Enable automatic location" still asks.
    func testNothingIsAskedUnpromptedBeforeTheAccountAllowsAI() async {
        let (model, _, city, context, _) = fixture()
        context.mayAskUnprompted = false
        await model.activate(context: context)
        XCTAssertEqual(city.requests, [], "No location prompt over the AI consent page")
        XCTAssertNil(model.presentation)
        let (denied, _, _, deniedContext, _) = fixture(.notDetermined, .denied)
        deniedContext.mayAskUnprompted = false
        await denied.activate(context: deniedContext)
        XCTAssertNil(denied.presentation, "No manual city sheet either")
        await model.activate(context: context, forceCity: true, offerCityFallback: false)
        XCTAssertEqual(city.requests, [true], "A tap on Enable automatic location still asks")
        let (allowed, _, allowedCity, allowedContext, _) = fixture()
        allowedContext.mayAskUnprompted = false
        await allowed.activate(context: allowedContext)
        allowedContext.mayAskUnprompted = true
        await allowed.activate(context: allowedContext)
        XCTAssertEqual(allowedCity.requests, [], "AI consent does not authorize a location prompt")
    }

    /// The app asks for nothing on its own until this launch's profile (or the person's Allow) says AI is allowed.
    func testUnpromptedPermissionAsksWaitForThisLaunchsAIConsent() async throws {
        let suite = "ClientPermissionsTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let app = AppModel(defaults: defaults)
        addTeardownBlock { await app.drain() }
        app.useLiveBackend = true; app.isOnboarded = true
        XCTAssertFalse(app.mayAskUnprompted, "Before the profile answers")
        app.applyProfile(AccountProfile(onboarded: true, aiConsent: false))
        XCTAssertFalse(app.mayAskUnprompted, "While the consent page shows")
        app.applyProfile(AccountProfile(onboarded: true, aiConsent: true))
        XCTAssertTrue(app.mayAskUnprompted)
    }

    func testDenialOffersManualFallbackOnceAndPreservesChosenCity() async {
        let (model, _, _, context, _) = fixture(.notDetermined, .denied)
        context.location = .init(city: "Previous city", country: "Country", capturedAt: "2026-01-01T00:00:00Z")
        await model.activate(context: context)
        XCTAssertNil(context.location); XCTAssertEqual(context.clears, 1); XCTAssertEqual(model.presentation, .city)
        model.presentation = nil
        context.location = .init(city: "Chosen city", country: "Country", capturedAt: "2026-01-01T00:00:00Z", source: .manual)
        await model.activate(context: context)
        XCTAssertEqual(context.location?.city, "Chosen city"); XCTAssertEqual(context.clears, 1)
        XCTAssertNil(model.presentation)
    }
    func testPermissionDeclinedFromSystemPromptGoesToFallback() async {
        let (model, _, city, context, _) = fixture()
        city.denyRequest = true
        await model.activate(context: context, forceCity: true)
        XCTAssertEqual(model.cityPermission, .denied); XCTAssertEqual(model.presentation, .city)
        XCTAssertNil(context.location); XCTAssertFalse(model.updatingCity)
    }
    func testDismissingCityFallbackDoesNotNagAfterRelaunch() async {
        let (model, notifications, city, context, defaults) = fixture(.denied, .denied)
        await model.activate(context: context)
        XCTAssertEqual(model.presentation, .city)
        model.presentation = nil
        let relaunched = ClientPermissions(notifications: notifications, city: city, defaults: defaults)
        relaunched.configure(scope: "account-a")
        await relaunched.activate(context: context)
        XCTAssertNil(relaunched.presentation)
        XCTAssertTrue(relaunched.canChooseCity)
        // The city is the person's: opening their Family (the same account, another owner) never asks again.
        relaunched.configure(scope: "account-a|owner:7d0c2a8e-4a51-4d0e-9a55-0d7c7f1b2a10")
        await relaunched.activate(context: context)
        XCTAssertNil(relaunched.presentation)
        relaunched.configure(scope: "account-b")
        await relaunched.activate(context: context)
        XCTAssertEqual(relaunched.presentation, .city)
    }
    func testAllowOnceExpiryDoesNotCauseAnotherAutomaticPrompt() async {
        let (model, notifications, city, context, defaults) = fixture()
        await model.activate(context: context, forceCity: true)
        city.authorization = .notDetermined
        let relaunched = ClientPermissions(notifications: notifications, city: city, defaults: defaults)
        relaunched.configure(scope: "account-a")
        await relaunched.activate(context: context)
        XCTAssertEqual(city.requests.count, 1)
        XCTAssertTrue(relaunched.canChooseCity)
        await relaunched.activate(context: context, forceCity: true)
        XCTAssertEqual(city.requests.count, 2)
    }
    func testNotificationIntroIsContextualOnceAndSettingsChangesHideBadge() async {
        let (model, notifications, _, _, _) = fixture()
        await model.refreshStatus()
        XCTAssertNil(model.presentation); XCTAssertTrue(model.notificationNeedsAttention)
        model.enteredToday(true); XCTAssertEqual(model.presentation, .notifications)
        model.presentation = nil; model.enteredToday(false); model.enteredToday(true)
        XCTAssertNil(model.presentation)
        notifications.current = .denied
        await model.requestNotifications()
        XCTAssertEqual(notifications.requests, 0); XCTAssertTrue(model.notificationNeedsAttention)
        notifications.current = .authorized
        await model.refreshStatus()
        XCTAssertFalse(model.notificationNeedsAttention)
    }
    func testNotificationGrantAndProvisionalAlreadyHavePermission() async {
        let (model, notifications, _, _, _) = fixture()
        await model.requestNotifications()
        XCTAssertEqual(notifications.requests, 1); XCTAssertFalse(model.notificationNeedsAttention)
        for state in [NotificationPermission.provisional, .ephemeral] {
            notifications.current = state; await model.refreshStatus(); await model.requestNotifications()
            XCTAssertFalse(model.notificationNeedsAttention); XCTAssertEqual(notifications.requests, 1)
        }
    }
    func testSwitchingAccountDoesNotSaveAnOldLocationResult() async {
        let (model, _, city, context, _) = fixture(.authorized, .authorized)
        city.hold = true
        let task = Task { await model.activate(context: context) }
        while city.waiting == nil { await Task.yield() }
        context.contextID = UUID(); model.configure(scope: "account-b")
        city.resolve()
        await task.value
        XCTAssertNil(context.location); XCTAssertEqual(context.updates, 0); XCTAssertFalse(model.updatingCity)
    }
    func testAutomaticRefreshKeepsAChosenCityUntilTheUserAsks() async {
        let (model, _, city, context, _) = fixture(.authorized, .authorized)
        context.location = .init(city: "Chosen city", country: "Country", capturedAt: "2026-01-01T00:00:00Z", source: .manual)
        await model.activate(context: context)
        XCTAssertEqual(context.location?.city, "Chosen city"); XCTAssertTrue(city.requests.isEmpty)
        await model.activate(context: context, forceCity: true)
        XCTAssertEqual(context.location?.source, .device); XCTAssertEqual(city.requests.count, 1)
    }
    func testTemporaryLocationFailureAllowsManualChoiceAndCanRetry() async {
        let (model, _, city, context, _) = fixture(.authorized, .authorized)
        city.fail = true; await model.activate(context: context)
        XCTAssertTrue(model.canChooseCity); XCTAssertNotNil(model.cityError)
        city.fail = false; await model.activate(context: context, forceCity: true)
        XCTAssertNil(model.cityError); XCTAssertNotNil(context.location)
    }
}

@MainActor private final class TestNotifications: NotificationPermissionReading {
    var current: NotificationPermission; var requests = 0
    init(_ state: NotificationPermission) { current = state }
    func status() async -> NotificationPermission { current }
    func request() async throws { requests += 1; current = .authorized }
}
@MainActor private final class TestCity: CityPermissionReading {
    var authorization: CityPermission; var requests: [Bool] = []; var denyRequest = false; var fail = false; var hold = false
    var waiting: CheckedContinuation<TodayLocation, Error>?
    init(_ state: CityPermission) { authorization = state }
    func read(requestPermission: Bool) async throws -> TodayLocation {
        requests.append(requestPermission)
        if denyRequest { authorization = .denied; throw TodayCityReader.CityError.denied }
        if fail { throw TodayCityReader.CityError.unavailable }
        authorization = .authorized
        if hold { return try await withCheckedThrowingContinuation { waiting = $0 } }
        return sample
    }
    var sample: TodayLocation { .init(city: "Test city", country: "Test country", capturedAt: ISO8601DateFormatter().string(from: Date()), source: .device) }
    // Deliberately deliver after cancellation to verify the account fence as well.
    func cancel() {}
    func resolve() { waiting?.resume(returning: sample); waiting = nil }
}
@MainActor private final class TestContext: PermissionContext {
    var isLive = true; var mayAskUnprompted = true; var takesDeviceCity = true; var contextID = UUID(); var location: TodayLocation?; var clears = 0; var updates = 0
    func updateLocation(_ location: TodayLocation?, clear: Bool) async throws {
        updates += 1
        if clear { self.location = nil; clears += 1 } else { self.location = location }
    }
}
