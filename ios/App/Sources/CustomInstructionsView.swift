import SwiftUI
import InstantClient

struct CustomInstructionsView: View {
    var body: some View {
        SettingsPage(title: String(localized: "Personality"), space: true) {
            PanelScroll { CustomInstructionsSection(showsTitle: false) }
                .scrollDismissesKeyboard(.interactively)
        }
    }
}

struct CustomInstructionsSection: View {
    @Environment(AppModel.self) private var model
    var showsTitle = true
    var body: some View {
        CustomInstructionsEditor(showsTitle: showsTitle, kept: model.keptCustomInstructions)
            .id(model.driveLinkContext)
    }
}

enum PersonalityDraft {
    static func toggling(_ sentence: String, in text: String) -> String {
        guard text.contains(sentence) else {
            return text + (text.isEmpty || text.utf8.last == 10 ? "" : "\n") + sentence
        }
        return text.components(separatedBy: "\n").compactMap { line in
            guard line.contains(sentence) else { return line }
            let remaining = line.replacingOccurrences(of: sentence, with: "")
            return remaining.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : remaining
        }.joined(separator: "\n")
    }
}

private struct CustomInstructionsEditor: View {
    @Environment(AppModel.self) private var model
    let showsTitle: Bool
    @State private var draft = ""
    @State private var baseline: String?
    @State private var loading = true
    @State private var saving = false
    @State private var feedback: SettingsSaveFeedback?

    init(showsTitle: Bool, kept: String?) {
        self.showsTitle = showsTitle
        _draft = State(initialValue: kept ?? "")
        _baseline = State(initialValue: kept)
        _loading = State(initialValue: kept == nil)
    }

    private var clean: String { draft.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var valid: Bool { clean.utf16.count <= 4000 && !clean.contains("\0") }
    private var canSave: Bool { model.groupPermissions.editsAgent && !saving && valid && baseline != nil && clean != baseline }
    private var editableDraft: Binding<String> { $feedback.clearingOnEdit($draft) }
    private var editable: Bool { model.groupPermissions.editsAgent }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            if showsTitle { SectionEyebrow(text: String(localized: "Personality")) }
            Text(editable ? String(localized: "What should \(model.assistantName) be like?") : FamilyText.ownerOnly)
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            if loading {
                ProgressView("Loading personality…")
            } else if let baseline {
                choices(text: editable ? draft : baseline)
                if editable {
                    editor
                    if !valid {
                        Text(clean.utf16.count > 4000 ? String(localized: "Use 4,000 characters or fewer.") : String(localized: "Remove null characters."))
                            .font(AppFont.meta).foregroundStyle(InstantStyle.destructive)
                    }
                    Button(saving ? String(localized: "Saving…") : String(localized: "Save")) { Task { await save() } }
                        .buttonStyle(PrimaryButtonStyle()).disabled(!canSave)
                        .accessibilityIdentifier("custom-instructions.save")
                } else {
                    Text(baseline.isEmpty ? String(localized: "No personality set.") : baseline)
                        .font(AppFont.body).textSelection(.enabled)
                }
            }
            SettingsSaveStatus(feedback: $feedback, savedIdentifier: "custom-instructions.saved")
            if case .error = feedback, !saving {
                Button("Retry") { Task { await load() } }.buttonStyle(SecondaryButtonStyle())
            }
        }
        .task { await load() }
    }

    private func choices(text: String) -> some View {
        WrappingFlow(spacing: AppSpace.s2) {
            choice(String(localized: "Warm"), sentence: String(localized: "Be warm and encouraging."), text: text)
            choice(String(localized: "Funny"), sentence: String(localized: "Be playful and joke a little."), text: text)
            choice(String(localized: "Direct"), sentence: String(localized: "Be brief. Lead with the answer."), text: text)
            choice(String(localized: "Professional"), sentence: String(localized: "Be careful and professional."), text: text)
        }
        .disabled(!editable || saving)
    }

    private func choice(_ title: String, sentence: String, text: String) -> some View {
        let selected = text.contains(sentence)
        return Button(title) { editableDraft.wrappedValue = PersonalityDraft.toggling(sentence, in: draft) }
            .buttonStyle(ChoiceChipStyle(selected: selected))
            .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private var editor: some View {
        PersonalityTextEditor(text: editableDraft, placeholder: String(localized: "e.g. Keep it short, joke a little, call me boss."))
            .frame(minHeight: 160)
            .padding(AppSpace.s2).fieldSurface(cornerRadius: AppRadii.lg)
            .accessibilityLabel("Personality").accessibilityIdentifier("custom-instructions.text")
            .disabled(saving)
    }

    private func load() async {
        loading = baseline == nil
        feedback = nil
        let context = model.driveLinkContext
        let prior = baseline
        defer { if model.driveLinkContext == context { loading = false } }
        guard let client = model.liveClient() else {
            feedback = .error(String(localized: "Connect to your account to edit Personality."))
            return
        }
        do {
            let profile = try await client.profile()
            guard !Task.isCancelled, model.driveLinkContext == context, baseline == prior, !saving else { return }
            guard let value = profile.customInstructions else {
                feedback = .error(String(localized: "Personality is not available on this server yet."))
                return
            }
            if prior == nil || draft == prior { draft = value }
            baseline = value
            ConversationStore.keep(value, named: "custom-instructions", scope: context?.scope)
        } catch {
            if !Task.isCancelled, model.driveLinkContext == context, baseline == prior, !saving {
                feedback = .error(error.localizedDescription)
            }
        }
    }

    private func save() async {
        guard canSave, let client = model.liveClient() else { return }
        let context = model.driveLinkContext, value = clean
        saving = true
        defer { saving = false }
        do {
            let profile = try await client.updateProfile(customInstructions: value)
            guard !Task.isCancelled, model.driveLinkContext == context else { return }
            guard profile.customInstructions == value else {
                feedback = .error(String(localized: "Couldn't save Personality. Try again."))
                return
            }
            baseline = value
            draft = value
            ConversationStore.keep(value, named: "custom-instructions", scope: context?.scope)
            feedback = .saved
        } catch {
            if !Task.isCancelled, model.driveLinkContext == context { feedback = .error(error.localizedDescription) }
        }
    }
}

private struct PersonalityTextEditor: UIViewRepresentable {
    @Binding var text: String
    let placeholder: String

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> DraftTextView {
        let metrics = UIFontMetrics(forTextStyle: .body)
        let view = DraftTextView()
        view.font = metrics.scaledFont(for: .systemFont(ofSize: AppFont.body.size))
        view.adjustsFontForContentSizeCategory = true
        view.textColor = UIColor(InstantStyle.ink)
        view.tintColor = UIColor(InstantStyle.forest)
        view.backgroundColor = .clear
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        view.lineSpacing = metrics.scaledValue(for: AppFont.body.leading)
        view.placeholder = placeholder
        view.placeholderLines = 0
        view.placeholderColor = UIColor(InstantStyle.tertiary)
        view.onTextChange = { [weak coordinator = context.coordinator] text in
            if let coordinator, coordinator.parent.text != text { coordinator.parent.text = text }
        }
        view.show(text)
        return view
    }

    func updateUIView(_ view: DraftTextView, context: Context) {
        context.coordinator.parent = self
        view.isEditable = context.environment.isEnabled
        view.placeholder = placeholder
        view.show(text)
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: DraftTextView, context: Context) -> CGSize? {
        let width = proposal.width ?? 320
        return CGSize(width: width, height: ceil(uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude)).height))
    }

    @MainActor final class Coordinator {
        var parent: PersonalityTextEditor
        init(_ parent: PersonalityTextEditor) { self.parent = parent }
    }
}
