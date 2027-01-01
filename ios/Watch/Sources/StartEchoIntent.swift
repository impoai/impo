import AppIntents

struct StartEchoIntent: AppIntent {
    static let title: LocalizedStringResource = "Start Rewind"
    static let description = IntentDescription("Start a Rewind and save the audio for transcription.")
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        if let failure = await WatchSessionModel.shared.begin(length: 0) { return .result(dialog: IntentDialog(stringLiteral: failure)) }
        return .result(dialog: "Rewind is on.")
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
