import SwiftUI
import InstantClient

/// Names describe voices in this Rewind; the saved-name library belongs to the account.
struct EchoPeopleView: View {
    let model: EchoNotesModel
    private struct Selection: Identifiable {
        let sessionId: String
        let person: EchoSpeakerLabel
        let labels: EchoSpeakerLabels
        var id: String { person.id }
    }
    @State private var editing: Selection?

    var body: some View {
        if let session = model.selectedSession, let labels = session.speakerLabels, !labels.items.isEmpty {
            VStack(alignment: .leading, spacing: AppSpace.s1) {
                SectionEyebrow(text: "Speakers")
                SpeakerFlow(spacing: AppSpace.s2) {
                    ForEach(labels.items) { person in
                        Button { model.speakerSaveError = nil; editing = Selection(sessionId: session.id, person: person, labels: labels) } label: {
                            Text(person.name ?? EchoSpeakerDisplay.placeholder(person.speaker))
                                .font(AppFont.scaled(13)).foregroundStyle(InstantStyle.ink)
                                .multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
                                .padding(.horizontal, 10).padding(.vertical, 8)
                                .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: 6, style: .continuous))
                                .frame(minHeight: 44).contentShape(Rectangle())
                        }.buttonStyle(PressStyle())
                            .accessibilityLabel("\(EchoSpeakerDisplay.placeholder(person.speaker)), \(person.name ?? "Add name")")
                            .accessibilityHint("Choose a name for this speaker throughout this Rewind.")
                            .accessibilityIdentifier("echo.person.\(person.speaker)")
                    }
                }
            }.accessibilityElement(children: .contain).accessibilityIdentifier("echo.people")
                .frame(maxWidth: .infinity, alignment: .leading)
                .sheet(item: $editing) { selection in
                    EchoPersonEditor(model: model, sessionId: selection.sessionId, person: selection.person, labels: selection.labels)
                        .presentationDetents([.large]).presentationDragIndicator(.visible)
                        .presentationBackground(InstantStyle.paper)
                }
        }
    }
}

private struct EchoPersonEditor: View {
    let model: EchoNotesModel
    let sessionId: String
    let person: EchoSpeakerLabel
    let labels: EchoSpeakerLabels
    @State private var draft: String
    @Environment(\.dismiss) private var dismiss

    init(model: EchoNotesModel, sessionId: String, person: EchoSpeakerLabel, labels: EchoSpeakerLabels) {
        self.model = model; self.sessionId = sessionId; self.person = person; self.labels = labels
        _draft = State(initialValue: person.name ?? "")
    }
    private var trimmedName: String { draft.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    VStack(alignment: .leading, spacing: AppSpace.s4) {
                        Text("Who is \(EchoSpeakerDisplay.placeholder(person.speaker))?").font(AppFont.h1)
                            .fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
                        if !person.sample.isEmpty {
                            Text("“\(person.sample)”").font(AppFont.body).lineSpacing(5).foregroundStyle(InstantStyle.ink)
                                .fixedSize(horizontal: false, vertical: true)
                                .padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading)
                                .paperSurface()
                        }
                    }
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        TextField("Name", text: $draft).font(AppFont.body).textContentType(.name)
                            .textInputAutocapitalization(.words).autocorrectionDisabled()
                            .padding(.horizontal, AppSpace.s3).frame(minHeight: 44)
                            .fieldSurface()
                            .accessibilityLabel("Speaker name").accessibilityIdentifier("echo.person.name")
                            .submitLabel(.done).onSubmit { if canSave { save(trimmedName) } }
                        Text("Updates the note and transcription. Names are saved to your account for next time.")
                            .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            .fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("echo.person.help")
                        if trimmedName.unicodeScalars.count > 80 {
                            Text("Use 80 characters or fewer.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        }
                    }
                    if let error = model.speakerSaveError {
                        Text(error).font(AppFont.ui).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("echo.person.error")
                        Button("Refresh Rewind") {
                            Task {
                                if let id = model.selectedSession?.id { await model.open(id) }
                                dismiss()
                            }
                        }.buttonStyle(TextButtonStyle())
                    }
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        Text("Saved names".uppercased()).font(AppFont.eyebrow).foregroundStyle(InstantStyle.muted)
                            .frame(maxWidth: .infinity, alignment: .leading).padding(.bottom, AppSpace.s1)
                            .accessibilityLabel("Saved names").accessibilityAddTraits(.isHeader)
                            .accessibilityIdentifier("echo.person.saved-heading")
                        if model.loadingSpeakerNames { ProgressView("Loading names…") }
                        else if let error = model.speakerNamesError {
                            Text(error).font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                            Button("Try again") { Task { await model.findSpeakerNames(draft) } }.buttonStyle(TextButtonStyle())
                        } else if model.savedSpeakerNames.isEmpty {
                            Text(trimmedName.isEmpty ? "Names you add will appear here." : "No saved names match.")
                                .font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                        } else {
                            ForEach(model.savedSpeakerNames) { saved in
                                Button { save(saved.name) } label: {
                                    ListRowLabel(icon: "user", title: saved.name, detail: nil, trailing: saved.id == person.nameId ? "checkmark" : nil)
                                }.buttonStyle(RowPressStyle()).padding(.horizontal, -AppSpace.s3).accessibilityIdentifier("echo.person.saved.\(saved.id)")
                            }
                        }
                    }
                    if person.name != nil {
                        Button("Remove name from this Rewind") { save(nil) }.buttonStyle(TextButtonStyle())
                            .accessibilityIdentifier("echo.person.remove")
                    }
                }.fixedSize(horizontal: false, vertical: true).padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s5)
            }.background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
                .navigationTitle("Name speaker").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button(model.savingSpeaker ? "Saving…" : "Save") { save(trimmedName) }
                            .disabled(!canSave).accessibilityIdentifier("echo.person.save")
                    }
                }
                .disabled(model.savingSpeaker).interactiveDismissDisabled(model.savingSpeaker)
                .task(id: draft) { await model.findSpeakerNames(draft) }
        }.tint(InstantStyle.forest)
    }
    private var canSave: Bool { !model.savingSpeaker && !trimmedName.isEmpty && trimmedName.unicodeScalars.count <= 80 }
    private func save(_ name: String?) {
        Task { if await model.nameSpeaker(sessionId: sessionId, speaker: person.speaker, name: name, labels: labels) { dismiss() } }
    }
}

/// Wraps speaker badges onto as many lines as they need.
private struct SpeakerFlow: Layout {
    var spacing: CGFloat
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        var x: CGFloat = 0, y: CGFloat = 0, line: CGFloat = 0, widest: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(ProposedViewSize(width: width, height: nil))
            if x > 0, x + size.width > width { y += line + spacing; x = 0; line = 0 }
            x += size.width + spacing; line = max(line, size.height); widest = max(widest, x - spacing)
        }
        return CGSize(width: min(widest, width), height: y + line)
    }
    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX, y = bounds.minY, line: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(ProposedViewSize(width: bounds.width, height: nil))
            if x > bounds.minX, x + size.width > bounds.maxX { y += line + spacing; x = bounds.minX; line = 0 }
            view.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(width: min(size.width, bounds.width), height: size.height))
            x += size.width + spacing; line = max(line, size.height)
        }
    }
}
