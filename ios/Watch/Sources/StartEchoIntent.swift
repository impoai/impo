import AppIntents

/// "Start Rewind for one hour" from Siri, the Shortcuts app or the Action button; runs inside the watch app.
struct StartEchoIntent: AppIntent {
    static let title: LocalizedStringResource = "Start Rewind"
    static let description = IntentDescription("Start a Rewind on this watch for the chosen number of hours.")
    static let openAppWhenRun = true

    @Parameter(title: "Hours", default: 1, inclusiveRange: (1, 8))
    var hours: Int

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        let length = EchoDeepLink.allowedHours.contains(hours) ? hours : 1
        if let failure = await WatchSessionModel.shared.begin(length: TimeInterval(length * 3600)) { return .result(dialog: IntentDialog(stringLiteral: failure)) }
        let duration = String(localized: "\(length) hours")
        return .result(dialog: "Rewind is on for \(duration).")
    }
}

struct AskImpoIntent: AppIntent {
    static let title: LocalizedStringResource = "Ask Impo"
    static let description = IntentDescription("Start a voice message for your Main Chat.")
    static let openAppWhenRun = true

    @MainActor func perform() async throws -> some IntentResult {
        WatchSessionModel.shared.openQuestion()
        return .result()
    }
}

struct ImpoShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: StartEchoIntent(), phrases: ["Start Rewind with \(.applicationName)", "Begin a Rewind with \(.applicationName)"],
                    shortTitle: "Start Rewind", systemImageName: "backward.fill")
        AppShortcut(intent: AskImpoIntent(), phrases: ["Ask \(.applicationName)", "Send a message with \(.applicationName)"],
                    shortTitle: "Ask Impo", systemImageName: "mic.fill")
    }
}
