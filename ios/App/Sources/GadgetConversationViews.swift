import SwiftUI
import InstantClient

/// How a gadget conversation reads as the person and the gadget talking (contracts/gadget-conversation.md).
/// iOS is the copy reference; Web and Android use these strings.
enum GadgetConversationText {
    /// The gadget whose conversation this is, or "your gadget" when it is not known here.
    static func name(_ gadgetName: String?) -> String {
        let name = gadgetName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return name.isEmpty ? String(localized: "your gadget") : name
    }

    /// The name at the start of a line: "Your gadget" for the fallback.
    static func speaker(_ gadgetName: String?) -> String {
        let name = gadgetName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return name.isEmpty ? String(localized: "Your gadget") : name
    }

    static func saidTo(_ gadgetName: String?) -> String { String(localized: "Said to \(String(describing: name(gadgetName)))") }
    static let spokenAloud = String(localized: "Spoken aloud")
    static func liveTitle(_ gadgetName: String?) -> String { String(localized: "Live with \(String(describing: name(gadgetName)))") }
    static func liveRow(minutes: Int) -> String { String(localized: "Live · \(String(describing: minutes)) min") }

    static func transcriptLine(_ line: GadgetTranscriptLine, gadgetName: String?) -> String {
        "\(line.fromGadget ? speaker(gadgetName) : String(localized: "You")): \(line.text)"
    }

    /// A Live session's length in whole minutes, at least one.
    static func liveMinutes(startedAt: String, endedAt: String) -> Int {
        guard let start = ChatDayContext.parse(startedAt), let end = ChatDayContext.parse(endedAt) else { return 1 }
        return max(1, Int((end.timeIntervalSince(start) / 60).rounded()))
    }

    static func time(_ date: Date?, locale: Locale = .current, timeZone: TimeZone = .current) -> String? {
        guard let date else { return nil }
        return CachedFormatter.date("time-short", zone: timeZone, locale: locale) { $0.dateStyle = .none; $0.timeStyle = .short }.string(from: date)
    }

    static func eventRow(label: String, time: String?) -> String { [time, label].compactMap { $0 }.joined(separator: " · ") }

    static func eventAccessibility(label: String, time: String?, gadgetName: String?) -> String {
        "\(speaker(gadgetName)): \(label)" + (time.map { ", \($0)" } ?? "")
    }
}

/// Which messages a conversation shows.
enum ConversationRowRules {
    /// A finished reply with nothing to show is left out: the gadget chose to stay quiet.
    /// A reply still streaming, or one that failed or stopped, stays.
    static func visible(_ messages: [ChatMessage]) -> [ChatMessage] {
        messages.filter { !($0.role == "assistant" && $0.status == "completed" && !$0.hasContent && !$0.replyOpen) }
    }
}

/// A gadget event: a centered, muted line between hairlines, styled like the New messages separator.
struct GadgetEventRow: View {
    let label: String
    let date: Date?
    let gadgetName: String?

    var body: some View {
        let time = GadgetConversationText.time(date)
        HStack(spacing: AppSpace.s3) {
            Rectangle().fill(InstantStyle.border).frame(height: AppLayout.hairline)
            Text(GadgetConversationText.eventRow(label: label, time: time)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                .layoutPriority(1)
            Rectangle().fill(InstantStyle.border).frame(height: AppLayout.hairline)
        }
        .padding(.vertical, AppSpace.s1)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(GadgetConversationText.eventAccessibility(label: label, time: time, gadgetName: gadgetName))
        .accessibilityIdentifier("gadget.message.event")
    }
}

/// A Live session or Call that ended: a centered line that opens its transcript.
struct GadgetLiveRow: View {
    let title: String
    var identifier = "gadget.message.live"
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: AppSpace.s1) {
                Text(title)
                ImpoIcon("chevron-right", size: 13).accessibilityHidden(true)
            }
            .font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.muted)
            .frame(minHeight: 44).frame(maxWidth: .infinity).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(title)
        .accessibilityHint("Shows the transcript")
        .accessibilityIdentifier(identifier)
    }
}

/// The small line under a message said to, or spoken by, the gadget; without an icon, the
/// author above someone else's message in a shared gadget's conversation.
struct GadgetMessageCaption: View {
    let icon: String?
    let text: String
    var trailing = false
    var identifier = "gadget.message.caption"

    var body: some View {
        HStack(spacing: AppSpace.s1) {
            if let icon { ImpoIcon(icon, size: 12).accessibilityHidden(true) }
            Text(text)
        }
        .font(AppFont.scaled(11)).foregroundStyle(InstantStyle.muted)
        .frame(maxWidth: .infinity, alignment: trailing ? .trailing : .leading)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier(identifier)
    }
}

/// A Live session's or Call's transcript, opened from its row: one "Speaker: words" line each.
struct GadgetLiveTranscriptSheet: Identifiable {
    let id: String
    let title: String
    let lines: [String]
}

struct GadgetLiveTranscriptView: View {
    @Environment(\.dismiss) private var dismiss
    let sheet: GadgetLiveTranscriptSheet

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            ZStack {
                Text(sheet.title).font(AppFont.navigationTitle).lineLimit(1)
                    .padding(.horizontal, 64).accessibilityAddTraits(.isHeader)
                HStack {
                    Spacer()
                    Button { dismiss() } label: { Text("Done").frame(minWidth: 44, minHeight: 44) }
                }
            }
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    ForEach(sheet.lines.indices, id: \.self) { index in
                        Text(sheet.lines[index])
                            .font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink)
                            .fixedSize(horizontal: false, vertical: true).textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }.padding(.bottom, AppSpace.s6)
            }
        }
        .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s3)
        .foregroundStyle(InstantStyle.ink)
        .accessibilityIdentifier("gadget.live.transcript")
    }
}
