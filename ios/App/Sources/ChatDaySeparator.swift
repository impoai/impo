import SwiftUI

/// Calendar labels are presentation state; message timestamps and server order never change.
struct ChatDayContext: Equatable {
    var now: Date = Date()
    var timeZone: TimeZone = .current

    var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        return calendar
    }

    var nextMidnight: Date? { calendar.dateInterval(of: .day, for: now)?.end }

    func separators(for messages: [ChatMessage]) -> [String: String] {
        let calendar = calendar
        let today = calendar.startOfDay(for: now)
        let yesterday = calendar.date(byAdding: .day, value: -1, to: today)
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = calendar
        formatter.timeZone = timeZone
        formatter.dateFormat = "MMM d, yyyy"
        var previousDay: Date?
        var labels: [String: String] = [:]
        for message in messages {
            guard let date = message.createdAt, date.timeIntervalSinceReferenceDate.isFinite else { continue }
            let day = calendar.startOfDay(for: date)
            defer { previousDay = day }
            guard previousDay != day else { continue }
            labels[message.id] = day == today ? "Today" : day == yesterday ? "Yesterday" : formatter.string(from: date)
        }
        return labels
    }

    private static let utc: Calendar = {
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = TimeZone(secondsFromGMT: 0)!; return calendar
    }()

    static func parse(_ value: String?) -> Date? {
        guard let value else { return nil }
        // Foundation normalizes impossible dates (for example Feb 30), so validate
        // the written Gregorian date before accepting a complete, zoned timestamp.
        let pattern = #"^[0-9]{4}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12][0-9]|3[01])T(?:[01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9](?:\.[0-9]+)?(?:Z|[+-](?:[01][0-9]|2[0-3]):[0-5][0-9])$"#
        guard value.range(of: pattern, options: .regularExpression) == value.startIndex..<value.endIndex else { return nil }
        let parts = value.prefix(10).split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3, parts[0] > 0 else { return nil }
        guard let month = utc.date(from: DateComponents(year: parts[0], month: parts[1], day: 1)),
              let days = utc.range(of: .day, in: .month, for: month), days.contains(parts[2]) else { return nil }
        return ServerDate.parse(value)
    }
}

/// Server timestamps (ISO 8601, with or without fractional seconds). The formatters are built once:
/// views parse dates on every render (docs/ios-rendering.md rule 8). ISO8601DateFormatter is thread-safe.
enum ServerDate {
    nonisolated(unsafe) private static let fractional: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter(); formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]; return formatter
    }()
    nonisolated(unsafe) private static let whole = ISO8601DateFormatter()

    static func parse(_ value: String) -> Date? { fractional.date(from: value) ?? whole.date(from: value) }
}

/// Formatters whose configuration depends on a value (a zone, a locale), built once per configuration:
/// creating one loads ICU data and blocks for milliseconds (docs/ios-rendering.md rule 8; Sentry IMPO-IOS-3).
/// The key names every setting `make` applies. Formatting is thread-safe and a cached formatter is never mutated.
enum CachedFormatter {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var formatters: [String: Formatter] = [:]

    static func formatter<F: Formatter>(_ key: String, make: () -> F) -> F {
        lock.lock(); defer { lock.unlock() }
        if let cached = formatters[key] as? F { return cached }
        let formatter = make()
        formatters[key] = formatter
        return formatter
    }

    /// A `DateFormatter` with a fixed format or styles, in `zone` (nil: the device zone) and `locale`.
    static func date(_ key: String, zone: TimeZone? = nil, locale: Locale? = nil, configure: (DateFormatter) -> Void) -> DateFormatter {
        formatter("date|\(key)|\(zone?.identifier ?? "-")|\(locale?.identifier ?? "-")") {
            let formatter = DateFormatter()
            if let locale { formatter.locale = locale }
            if let zone { formatter.timeZone = zone }
            configure(formatter)
            return formatter
        }
    }
}

struct ChatDaySeparator: View {
    let label: String

    var body: some View {
        // A small frosted capsule on the background (the frosted-green Draft).
        Text(label).font(AppFont.scaled(11, weight: .medium)).foregroundStyle(InstantStyle.muted)
            .padding(.horizontal, 10).padding(.vertical, 4)
            .background(InstantStyle.frostedCard, in: Capsule())
            .overlay(Capsule().strokeBorder(InstantStyle.frostedCardEdge, lineWidth: 0.5))
            .frame(maxWidth: .infinity)
        .padding(.top, AppSpace.s4).padding(.bottom, AppSpace.s2)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label).accessibilityAddTraits(.isHeader)
        .accessibilityIdentifier("chat.daySeparator")
    }
}

private struct ChatDayRefresh: ViewModifier {
    @Environment(\.primaryPageActive) private var pageActive
    @Environment(\.scenePhase) private var phase
    @Binding var context: ChatDayContext

    private struct Schedule: Equatable {
        let context: ChatDayContext
        let active: Bool
    }

    func body(content: Content) -> some View {
        content
            .onChange(of: pageActive && phase == .active, initial: true) { _, active in
                if active { context = ChatDayContext() }
            }
            .onReceive(NotificationCenter.default.publisher(for: UIApplication.significantTimeChangeNotification)) { _ in
                if pageActive { context = ChatDayContext() }
            }
            .onReceive(NotificationCenter.default.publisher(for: .NSSystemTimeZoneDidChange)) { _ in
                if pageActive { context = ChatDayContext() }
            }
            .primaryPageTask(id: Schedule(context: context, active: phase == .active)) {
                // One foreground timer to the next local midnight, including 23/25-hour DST days.
                // Leaving the screen or entering the background cancels it; no background polling.
                guard phase == .active, let midnight = context.nextMidnight else { return }
                do { try await Task.sleep(for: .seconds(max(0, midnight.timeIntervalSinceNow))) }
                catch { return }
                guard !Task.isCancelled else { return }
                context = ChatDayContext()
            }
    }
}

extension View {
    func refreshChatDays(_ context: Binding<ChatDayContext>) -> some View {
        modifier(ChatDayRefresh(context: context))
    }
}
