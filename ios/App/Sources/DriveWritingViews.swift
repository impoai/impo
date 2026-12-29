import SwiftUI
import UIKit
import InstantClient

struct DriveEditing: Identifiable {
    let id = UUID()
    let space: DriveWritingStore.Space
    let seed: DriveWriting
    let text: String
    let shown: DriveVersion?
    let continued: Bool
}

struct DriveEditorView: View {
    let editing: DriveEditing
    var toChat: ((String, Bool) -> Bool)? = nil
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @State private var text: String
    @State private var asksDiscard = false
    @State private var newer: DriveVersion?
    @State private var closed = false
    @State private var kept = DriveDraftClock()

    static let keepSeconds = 0.3

    init(editing: DriveEditing, toChat: ((String, Bool) -> Bool)? = nil) {
        self.editing = editing
        self.toChat = toChat
        _text = State(initialValue: editing.text)
    }

    private var itemId: String { editing.seed.itemId }
    private var isNew: Bool { editing.seed.isNew && editing.shown == nil }
    private var changed: Bool { text != editing.text || editing.continued }
    private var blank: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    private var fresh: Bool { isNew && editing.seed.unsaved == nil }
    private var canFinish: Bool { fresh && blank || DriveWriting.accepts(text) }

    var body: some View {
        NavigationStack {
            DriveTextEditor(text: $text, actions: selectionActions, focuses: true)
                .background(InstantStyle.paper)
                .safeAreaInset(edge: .top, spacing: 0) { note }
                .navigationTitle(editing.seed.name)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) {
                        Button("Cancel") { if changed { asksDiscard = true } else { close() } }.accessibilityIdentifier("drive.editor.cancel")
                    }
                    ToolbarItem(placement: .topBarTrailing) {
                        Button("Done") { finish(); dismiss() }.fontWeight(.semibold).disabled(!canFinish)
                            .accessibilityIdentifier("drive.editor.done")
                    }
                }
        }
        .tint(InstantStyle.forest)
        .interactiveDismissDisabled()
        .task(id: text) {
            do { try await Task.sleep(for: .seconds(Self.keepSeconds)) } catch { return }
            keep()
        }
        .onChange(of: text) { _, _ in if kept.isDue(after: Self.keepSeconds) { keep() } }
        .onChange(of: scenePhase) { _, phase in if phase != .active { keep() } }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.willResignActiveNotification)) { _ in keep() }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didEnterBackgroundNotification)) { _ in keep() }
        .onDisappear { keep() }
        .task { await look() }
        .syncs([SyncResource.drive]) { await look() }
        .confirmationDialog(String(localized: "Discard your changes?"), isPresented: $asksDiscard, titleVisibility: .visible) {
            Button(String(localized: "Discard changes"), role: .destructive) { close() }
            Button(String(localized: "Keep editing"), role: .cancel) {}
        }
        .accessibilityIdentifier("drive.editor")
    }

    @ViewBuilder private var note: some View {
        let message: String? = if text.utf8.count > DriveWriting.maximumTextBytes {
            String(localized: "This text is too long to save. Shorten it to finish.")
        } else if !fresh && text.isEmpty {
            String(localized: "A file can't be empty.")
        } else if let newer {
            DriveText.newer(DriveText.other(newer, agent: model.groupAgentName))
        } else {
            nil
        }
        if let message {
            Text(message).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s2)
                .background(InstantStyle.hover)
                .accessibilityIdentifier("drive.editor.note")
        }
    }

    private var selectionActions: [DriveTextEditor.Action] {
        guard let toChat, !isNew, canFinish else { return [] }
        var actions = [DriveTextEditor.Action(title: String(localized: "Ask \(model.groupAgentName)")) { quote in
            finish()
            if !toChat(quote, true) { dismiss() }
        }]
        if model.isFamilyContext && model.groupWorkAccess.allowsWork {
            actions.append(DriveTextEditor.Action(title: String(localized: "Comment in chat")) { quote in
                finish()
                if !toChat(quote, false) { dismiss() }
            })
        }
        return actions
    }

    private func keep() {
        guard !closed else { return }
        let stored = model.driveWriting.writing(itemId, in: editing.space)?.draft
        guard stored != text, changed || stored != nil else { return }
        model.driveWriting.keep(draft: text, for: editing.seed, shown: editing.shown, in: editing.space)
        kept.at = Date()
    }

    private func finish() {
        guard !closed else { return }
        keep()
        closed = true
        guard changed else { model.driveWriting.closeEditor(itemId, in: editing.space); return }
        guard canFinish else { return }
        model.driveWriting.finish(fresh && blank ? "" : text, itemId: itemId, in: editing.space)
        model.resumeDriveWriting()
    }

    private func close() {
        closed = true
        model.driveWriting.closeEditor(itemId, in: editing.space)
        dismiss()
    }

    private func look() async {
        guard !isNew, model.driveWritingSpace == editing.space, let client = model.listeningClient(),
              let current = try? await client.driveItem(itemId).item.currentVersion else { return }
        let own = model.driveWriting.writing(itemId, in: editing.space)
        if current.author?.isSelf == true, own?.sending != nil { return }
        let base = own?.base?.versionId ?? editing.shown?.id
        newer = current.id == base || current.id == own?.saved?.versionId ? nil : current
    }
}

struct DriveTextEditor: UIViewRepresentable {
    struct Action {
        let title: String
        let perform: (String) -> Void
    }

    @Binding var text: String
    var actions: [Action] = []
    var focuses = false

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UITextView {
        let view = Self.textView(focuses: focuses)
        view.delegate = context.coordinator
        view.text = text
        return view
    }

    static func textView(focuses: Bool) -> UITextView {
        let view = FocusingTextView()
        view.focusesInWindow = focuses
        view.font = UIFont.preferredFont(forTextStyle: .body)
        view.adjustsFontForContentSizeCategory = true
        view.backgroundColor = .clear
        view.alwaysBounceVertical = true
        view.keyboardDismissMode = .interactive
        view.textContainerInset = UIEdgeInsets(top: 16, left: 12, bottom: 24, right: 12)
        view.smartDashesType = .no
        view.smartQuotesType = .no
        view.smartInsertDeleteType = .no
        view.accessibilityIdentifier = "drive.editor.text"
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        context.coordinator.parent = self
    }

    @MainActor final class Coordinator: NSObject, UITextViewDelegate {
        var parent: DriveTextEditor

        init(_ parent: DriveTextEditor) { self.parent = parent }

        func textViewDidChange(_ textView: UITextView) {
            parent.text = textView.text
        }

        func textView(_ textView: UITextView, editMenuForTextIn range: NSRange, suggestedActions: [UIMenuElement]) -> UIMenu? {
            guard range.length > 0, !parent.actions.isEmpty, let selected = Range(range, in: textView.text) else { return nil }
            let quote = String(textView.text[selected])
            guard !quote.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
            let own = parent.actions.map { action in
                UIAction(title: action.title) { _ in action.perform(quote) }
            }
            return UIMenu(children: own + suggestedActions)
        }
    }
}

final class DriveDraftClock {
    var at = Date.distantPast

    func isDue(after seconds: TimeInterval, now: Date = Date()) -> Bool { now.timeIntervalSince(at) >= seconds }
}

private final class FocusingTextView: UITextView {
    var focusesInWindow = false

    override func didMoveToWindow() {
        super.didMoveToWindow()
        guard focusesInWindow, window != nil else { return }
        focusesInWindow = false
        let end = NSRange(location: (text as NSString).length, length: 0)
        selectedRange = end
        becomeFirstResponder()
        scrollRangeToVisible(end)
    }
}

struct DriveChangeLine: View {
    let file: DriveFileReference
    let author: MessageAuthor?
    @Environment(AppModel.self) private var model
    @Environment(DriveLinkRoute.self) private var files: DriveLinkRoute?

    var body: some View {
        Button {
            if let files, let context = model.driveLinkContext { files.open(DriveLink(itemID: file.itemId), from: context, using: model) }
        } label: {
            Text(DriveText.change(file, by: author?.name)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 10).padding(.vertical, 4)
                .background(InstantStyle.frostedCard, in: Capsule())
                .overlay(Capsule().strokeBorder(InstantStyle.frostedCardEdge, lineWidth: 0.5))
        }
        .buttonStyle(.plain)
        .frame(maxWidth: .infinity)
        .padding(.vertical, AppSpace.s1)
        .accessibilityIdentifier("chat.message.fileChange")
    }
}

struct DriveMessageFile: View {
    let file: DriveFileReference
    let trailing: Bool
    @Environment(AppModel.self) private var model
    @Environment(DriveLinkRoute.self) private var files: DriveLinkRoute?

    var body: some View {
        Button {
            if let files, let context = model.driveLinkContext { files.open(DriveLink(itemID: file.itemId), from: context, using: model) }
        } label: {
            DriveFileName(name: file.name ?? DriveText.title)
        }
        .buttonStyle(.plain)
        .frame(maxWidth: .infinity, alignment: trailing ? .trailing : .leading)
        .accessibilityIdentifier("chat.message.file")
    }
}

struct DriveComposerFile: View {
    let file: DriveFileReference
    let remove: () -> Void

    var body: some View {
        HStack(spacing: AppSpace.s1) {
            DriveFileName(name: file.name ?? DriveText.title)
            Button(action: remove) {
                ImpoIcon("x", size: 14).foregroundStyle(InstantStyle.icon).frame(width: 36, height: 36).contentShape(Rectangle())
            }
            .accessibilityLabel(String(localized: "Remove file"))
            .accessibilityIdentifier("chat.input.file.remove")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, AppSpace.s3)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("chat.input.file")
    }
}

private struct DriveFileName: View {
    let name: String

    var body: some View {
        HStack(spacing: 6) {
            ImpoIcon("file-text", size: 14).accessibilityHidden(true)
            Text(verbatim: name).lineLimit(1).truncationMode(.middle)
        }
        .font(AppFont.meta).foregroundStyle(InstantStyle.ink)
        .padding(.horizontal, 10).padding(.vertical, 6)
        .background(InstantStyle.secondary, in: Capsule())
    }
}
