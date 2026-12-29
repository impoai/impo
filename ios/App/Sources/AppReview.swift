import Foundation
import StoreKit
import SwiftUI

enum AppReviewRules {
    static let daysNeeded = 3
    static let messagesNeeded = 5
    static let delay = Duration.seconds(2)
    static let errorWindow: TimeInterval = 10 * 60
    static let cooldown: TimeInterval = 120 * 24 * 60 * 60

    struct Screen {
        var active = true
        var keyboard = false
        var recording = false
        var playing = false
        var covered = false

        var calm: Bool { active && !keyboard && !recording && !playing && !covered }
    }

    struct State {
        var days: Int
        var messages: Int
        var lastError: Date? = nil
        var lastRequest: Date? = nil
        var requestedVersions: Set<String> = []
    }

    static func allows(_ state: State, now: Date, version: String, goodMoment: Bool, calm: Bool, sameScreen: Bool) -> Bool {
        !version.isEmpty && goodMoment && calm && sameScreen
            && state.days >= daysNeeded && state.messages >= messagesNeeded
            && state.lastError.map { now.timeIntervalSince($0) >= errorWindow } != false
            && state.lastRequest.map { now.timeIntervalSince($0) >= cooldown } != false
            && !state.requestedVersions.contains(version)
    }
}

@MainActor @Observable
final class AppReviewProgress {
    enum Moment: Hashable {
        case chat, task(String), rewindList, rewind(String), photoRecap, group(String)
    }

    struct Event: Equatable {
        let id = UUID()
        let moment: Moment
    }

    private enum Key {
        static let days = "impo.review.days"
        static let messages = "impo.review.messages"
        static let lastError = "impo.review.lastError"
        static let lastRequest = "impo.review.lastRequest"
        static let versions = "impo.review.versions"
    }

    private let defaults: UserDefaults
    private let version: String
    private(set) var event: Event?

    init(defaults: UserDefaults) {
        self.defaults = defaults
        version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
    }

    func used(now: Date = .now) {
        var days = defaults.stringArray(forKey: Key.days) ?? []
        guard days.count < AppReviewRules.daysNeeded else { return }
        let day = Calendar(identifier: .gregorian).dateComponents([.year, .month, .day], from: now)
        guard let year = day.year, let month = day.month, let date = day.day else { return }
        let key = "\(year)-\(month)-\(date)"
        guard !days.contains(key) else { return }
        days.append(key)
        defaults.set(days, forKey: Key.days)
    }

    func sent() {
        used()
        let count = defaults.integer(forKey: Key.messages)
        if count < AppReviewRules.messagesNeeded { defaults.set(count + 1, forKey: Key.messages) }
    }

    func showedError(now: Date = .now) {
        defaults.set(now, forKey: Key.lastError)
    }

    func completed(_ moment: Moment) {
        event = Event(moment: moment)
    }

    func canRequest(now: Date = .now) -> Bool {
        let state = AppReviewRules.State(days: defaults.stringArray(forKey: Key.days)?.count ?? 0,
            messages: defaults.integer(forKey: Key.messages), lastError: defaults.object(forKey: Key.lastError) as? Date,
            lastRequest: defaults.object(forKey: Key.lastRequest) as? Date,
            requestedVersions: Set(defaults.stringArray(forKey: Key.versions) ?? []))
        return AppReviewRules.allows(state, now: now, version: version, goodMoment: true, calm: true, sameScreen: true)
    }

    func claim(now: Date = .now) -> Bool {
        guard canRequest(now: now) else { return false }
        defaults.set((defaults.stringArray(forKey: Key.versions) ?? []) + [version], forKey: Key.versions)
        defaults.set(now, forKey: Key.lastRequest)
        return true
    }
}

extension View {
    @ViewBuilder func appReview<Screen: Equatable>(_ progress: AppReviewProgress, on screen: Screen,
        moments: Set<AppReviewProgress.Moment>, busy: Bool = false, errors: [String?] = []) -> some View {
        #if targetEnvironment(macCatalyst)
        self
        #else
        modifier(AppReviewHost(progress: progress, screen: screen, moments: moments, busy: busy, errors: errors))
        #endif
    }
}

private struct AppReviewHost<Screen: Equatable>: ViewModifier {
    @Environment(\.requestReview) private var requestReview
    @Environment(\.scenePhase) private var scenePhase
    @Environment(ListeningModel.self) private var listening
    @Environment(AppModel.self) private var app
    @State private var candidate: AppReviewProgress.Event?
    @State private var anchor = UIView()
    @State private var keyboard = false

    let progress: AppReviewProgress
    let screen: Screen
    let moments: Set<AppReviewProgress.Moment>
    let busy: Bool
    let errors: [String?]

    private var blocked: Bool {
        let screen = AppReviewRules.Screen(active: scenePhase == .active, keyboard: keyboard,
            recording: listening.isListening || listening.isStarting || app.dictation.isActive,
            playing: ReadAloudPlayer.shared.phase != .idle,
            covered: busy || app.shouldPromptForPhone || app.familyJoin != nil || app.paywall != nil || listening.confirmingStop)
        return !screen.calm || errors.contains { $0 != nil }
    }

    func body(content: Content) -> some View {
        content
            .background(AppReviewAnchor(view: anchor).frame(width: 0, height: 0).allowsHitTesting(false))
            .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in keyboard = true; candidate = nil }
            .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardDidHideNotification)) { _ in keyboard = false }
            .onChange(of: screen) { _, _ in candidate = nil }
            .onChange(of: blocked) { _, blocked in if blocked { candidate = nil } }
            .onChange(of: errors, initial: true) { _, errors in
                if errors.contains(where: { $0 != nil }), scenePhase == .active, frontmost { progress.showedError() }
            }
            .onChange(of: progress.event) { _, event in
                guard let event, moments.contains(event.moment), !blocked, frontmost, progress.canRequest() else { return }
                candidate = event
            }
            .task(id: candidate) {
                guard candidate != nil, !blocked else { return }
                do { try await Task.sleep(for: AppReviewRules.delay) } catch { return }
                guard !Task.isCancelled, !blocked, frontmost, progress.claim() else { return }
                requestReview()
            }
            .onDisappear { candidate = nil }
    }

    private var frontmost: Bool {
        guard let window = anchor.window, window.isKeyWindow, window.windowScene?.activationState == .foregroundActive,
              var controller = window.rootViewController else { return false }
        while let presented = controller.presentedViewController { controller = presented }
        guard let view = controller.viewIfLoaded else { return false }
        return controller.transitionCoordinator == nil && !controller.isBeingDismissed && anchor.isDescendant(of: view)
    }
}

private struct AppReviewAnchor: UIViewRepresentable {
    let view: UIView
    func makeUIView(context: Context) -> UIView { view }
    func updateUIView(_ uiView: UIView, context: Context) {}
}
