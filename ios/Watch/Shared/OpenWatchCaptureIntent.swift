import AppIntents

enum WatchCapture: String, AppEnum {
    case ask, rewind

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Recording"
    static let caseDisplayRepresentations: [WatchCapture: DisplayRepresentation] = [
        .ask: "Ask Impo", .rewind: "Record with Rewind",
    ]
}

struct OpenWatchCaptureIntent: OpenIntent {
    static let title: LocalizedStringResource = "Start recording"
    static let isDiscoverable = false

    @Parameter(title: "Recording")
    var target: WatchCapture

    init() {}
    init(_ target: WatchCapture) { self.target = target }

    @MainActor func perform() async throws -> some IntentResult {
        #if !WATCH_WIDGET_EXTENSION
        WatchSessionModel.shared.open(target)
        #endif
        return .result()
    }
}
