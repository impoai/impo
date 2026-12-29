import InstantClient
import SwiftUI

struct ContentReportTarget: Identifiable, Equatable {
    let ownerID: String?
    let messageID: String?

    var id: String { messageID ?? "group:\(ownerID ?? "")" }
}

extension EnvironmentValues {
    @Entry var messageReport: (() -> Void)? = nil
}

enum ContentReportText {
    static func reason(_ reason: ContentReportReason) -> String {
        switch reason {
        case .harassment: String(localized: "Harassment")
        case .illegal: String(localized: "Illegal content")
        case .spam: String(localized: "Spam")
        case .other: String(localized: "Other")
        }
    }

    static var title: String { String(localized: "Report") }
    static var received: String { String(localized: "Thanks, we received your report.") }
}

@MainActor @Observable final class ContentReportRoute {
    static let shared = ContentReportRoute()
    var target: ContentReportTarget?

    func report(message id: String, in ownerID: String?) {
        target = ContentReportTarget(ownerID: ownerID, messageID: id)
    }
}

struct ContentReportSheet: View {
    let target: ContentReportTarget
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var reason: ContentReportReason?
    @State private var note = ""
    @State private var sending = false
    @State private var error: String?
    @State private var sent = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                Text(target.messageID == nil ? String(localized: "Report this group") : ContentReportText.title)
                    .font(AppFont.h3).accessibilityAddTraits(.isHeader)
                if sent {
                    Text(ContentReportText.received).font(AppFont.body).fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("report.received")
                    Button(String(localized: "Done")) { dismiss() }.buttonStyle(PrimaryButtonStyle())
                        .accessibilityIdentifier("report.done")
                } else {
                    Text("Why are you reporting this?").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    VStack(spacing: 0) {
                        ForEach(ContentReportReason.allCases, id: \.self) { item in
                            Button { reason = item } label: {
                                HStack {
                                    Text(ContentReportText.reason(item)).font(AppFont.ui)
                                    Spacer()
                                    if reason == item { ImpoIcon("check", size: 17).foregroundStyle(InstantStyle.forest) }
                                }
                                .frame(minHeight: 44).contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityAddTraits(reason == item ? .isSelected : [])
                            .accessibilityIdentifier("report.reason.\(item.rawValue)")
                            if item != ContentReportReason.allCases.last { Divider().overlay(InstantStyle.border) }
                        }
                    }
                    .padding(.horizontal, AppSpace.s3)
                    .paperSurface()
                    TextField(String(localized: "Add a note (optional)"), text: $note, axis: .vertical)
                        .lineLimit(3...6).font(AppFont.ui)
                        .padding(AppSpace.s3).paperSurface()
                        .onChange(of: note) { _, value in if value.count > 1000 { note = String(value.prefix(1000)) } }
                        .accessibilityIdentifier("report.note")
                    if let error {
                        Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.destructive)
                            .fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("report.error")
                    }
                    Button(sending ? String(localized: "Sending…") : String(localized: "Submit")) { submit() }
                        .buttonStyle(PrimaryButtonStyle()).disabled(reason == nil || sending)
                        .accessibilityIdentifier("report.submit")
                    Text("Only the Impo team sees reports.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }
            }
            .padding(AppSpace.s5)
        }
        .background(InstantBackground())
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private func submit() {
        guard let reason, !sending, let client = model.accountClient()?.owner(target.ownerID) else { return }
        sending = true
        error = nil
        Task {
            do {
                _ = try await client.report(reason: reason, note: note, messageID: target.messageID)
                sent = true
            } catch {
                self.error = FamilyText.message(for: error)
            }
            sending = false
        }
    }
}

extension View {
    func contentReportSheet() -> some View {
        modifier(ContentReportPresenter())
    }
}

private struct ContentReportPresenter: ViewModifier {
    @Bindable private var route = ContentReportRoute.shared

    func body(content: Content) -> some View {
        content.sheet(item: $route.target) { target in
            ContentReportSheet(target: target).primaryPagePresentation()
        }
    }
}

enum ContentReportRules {
    static func reportable(_ message: ChatMessage, fromAgent: Bool) -> Bool {
        guard message.sequence != nil, message.groupEvent == nil, !message.replyOpen, !message.isReplyPlaceholder else { return false }
        if fromAgent { return message.role == "assistant" }
        return message.othersAuthor != nil
    }
}
