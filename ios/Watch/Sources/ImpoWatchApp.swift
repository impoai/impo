import SwiftUI
import WidgetKit

/// Independent Rewind recording and quick messages to Main Chat through the paired iPhone.
@main
struct ImpoWatchApp: App {
    init() { WidgetCenter.shared.reloadAllTimelines() }
    private let session = WatchSessionModel.shared
    var body: some Scene {
        WindowGroup {
            EchoWatchView().environment(session)
                // Both watch-face shortcuts start recording directly; while a Rewind runs, the shortcut only opens the app.
                .onOpenURL { url in
                    if EchoDeepLink.isQuestion(url) { session.openQuestion() }
                    else if let hours = EchoDeepLink.hours(from: url) { session.start(length: TimeInterval(hours * 3600)) }
                }
        }
        // Parts left on the watch after the app went to the background are uploaded at the next refresh the system grants.
        .backgroundTask(.appRefresh) { _ in await session.drainInBackground() }
    }
}

/// The same dark frosted water on every watch screen. watchOS controls Always On dimming.
struct WatchFrostedBackground: View {
    var body: some View {
        GeometryReader { geometry in
            Image("FrostedBackgroundDark").resizable().scaledToFill()
                .frame(width: geometry.size.width, height: geometry.size.height).clipped()
        }.ignoresSafeArea().accessibilityHidden(true)
    }
}
