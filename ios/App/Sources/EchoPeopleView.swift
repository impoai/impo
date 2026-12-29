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
        // The sheet hangs on this unconditional container: a live pass that empties the labels must not close it.
        VStack(alignment: .leading, spacing: 0) { people }
            .sheet(item: $editing) { selection in
                EchoPersonEditor(model: model, sessionId: selection.sessionId, person: selection.person, labels: selection.labels)
                    .presentationDetents([.large]).presentationDragIndicator(.visible)
                    .presentationBackground(InstantStyle.paper)
            }
    }

    @ViewBuilder private var people: some View {
        if let session = model.selectedSession, let labels = session.speakerLabels, !labels.items.isEmpty {
            VStack(alignment: .leading, spacing: AppSpace.s1) {
                SectionEyebrow(text: String(localized: "Speakers"))
                WrappingFlow(spacing: AppSpace.s2) {
                    ForEach(labels.items) { person in
                        Button { model.speakerSaveError = nil; editing = Selection(sessionId: session.id, person: person, labels: labels) } label: {
                            // An unconfirmed suggestion reads as a question next to the placeholder.
                            Text(person.name ?? person.suggestion.map { "\(EchoSpeakerDisplay.placeholder(person.speaker)) · \($0.name)?" } ?? EchoSpeakerDisplay.placeholder(person.speaker))
                                .font(AppFont.scaled(13)).foregroundStyle(InstantStyle.ink)
                                .multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
                                .padding(.horizontal, 10).padding(.vertical, 8)
                                .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: 6, style: .continuous))
                                .frame(minHeight: 44).contentShape(Rectangle())
                        }.buttonStyle(PressStyle())
                            .accessibilityLabel("\(EchoSpeakerDisplay.placeholder(person.speaker)), \(person.name ?? person.suggestion.map { "maybe \($0.name)" } ?? String(localized: "Add name"))")
                            .accessibilityHint("Choose a name for this speaker throughout this Rewind.")
                            .accessibilityIdentifier("echo.person.\(person.speaker)")
                    }
                }
            }.accessibilityElement(children: .contain).accessibilityIdentifier("echo.people")
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// At most two yes/no checks at the top of the Note: "Yes" names the speaker, "No" and ✕ (not sure) drop the guess (contracts/echo-speaker-names.md, Questions).
struct EchoSpeakerQuestionsView: View {
    let model: EchoNotesModel

    var body: some View {
        if let session = model.selectedSession, let labels = session.speakerLabels, let questions = labels.questions, !questions.isEmpty {
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                SectionEyebrow(text: String(localized: "Who said this?"))
                ForEach(questions) { question in
                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                        HStack(alignment: .top, spacing: AppSpace.s2) {
                            Text("“\(question.sample)”").font(AppFont.body).foregroundStyle(InstantStyle.ink)
                                .fixedSize(horizontal: false, vertical: true).frame(maxWidth: .infinity, alignment: .leading)
                            Button { answer(question, yes: false, session: session, labels: labels) } label: { ImpoIcon("xmark").foregroundStyle(InstantStyle.muted).frame(width: 44, height: 44).contentShape(Rectangle()) }
                                .buttonStyle(.plain).padding(-AppSpace.s3).disabled(model.savingSpeaker)
                                .accessibilityLabel("Not sure, skip").accessibilityIdentifier("echo.question.skip.\(question.speaker)")
                        }
                        Text(question.owner == true ? String(localized: "Did you say this?") : String(localized: "Did \(question.name) say this?"))
                            .font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                        HStack(spacing: AppSpace.s2) {
                            Button("No") { answer(question, yes: false, session: session, labels: labels) }
                                .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("echo.question.no.\(question.speaker)")
                            Button("Yes") { answer(question, yes: true, session: session, labels: labels) }
                                .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("echo.question.yes.\(question.speaker)")
                        }.disabled(model.savingSpeaker)
                    }.padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading)
                        .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                        .accessibilityElement(children: .contain).accessibilityIdentifier("echo.question.\(question.speaker)")
                }
                if let error = model.speakerSaveError {
                    Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }
            }.frame(maxWidth: .infinity, alignment: .leading).accessibilityIdentifier("echo.questions")
        }
    }

    private func answer(_ question: EchoSpeakerQuestion, yes: Bool, session: EchoSession, labels: EchoSpeakerLabels) {
        model.speakerSaveError = nil
        Task { _ = await model.nameSpeaker(sessionId: session.id, speaker: question.speaker, name: yes ? question.name : nil, reject: !yes, labels: labels) }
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
                        Text("Who is \(String(describing: EchoSpeakerDisplay.placeholder(person.speaker)))?").font(AppFont.h1)
                            .fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
                        if !person.sample.isEmpty {
                            Text("“\(person.sample)”").font(AppFont.body).lineSpacing(5).foregroundStyle(InstantStyle.ink)
                                .fixedSize(horizontal: false, vertical: true)
                                .padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading)
                                .paperSurface()
                        }
                    }
                    if person.name == nil, let suggestion = person.suggestion {
                        VStack(alignment: .leading, spacing: AppSpace.s2) {
                            Text(String(localized: "Suggested").uppercased()).font(AppFont.eyebrow).foregroundStyle(InstantStyle.muted)
                                .accessibilityLabel("Suggested").accessibilityAddTraits(.isHeader)
                            Text("“\(suggestion.evidence)”").font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                                .fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("echo.person.suggestion.evidence")
                            Button { save(suggestion.name) } label: {
                                ListRowLabel(icon: "user", title: String(localized: "This is \(suggestion.name)"), detail: nil, trailing: nil)
                            }.buttonStyle(RowPressStyle()).padding(.horizontal, -AppSpace.s3).accessibilityIdentifier("echo.person.suggestion")
                        }
                    }
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        TextField(String(localized: "person.name", defaultValue: "Name"), text: $draft).font(AppFont.body).textContentType(.name)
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
                        Text(String(localized: "Saved names").uppercased()).font(AppFont.eyebrow).foregroundStyle(InstantStyle.muted)
                            .frame(maxWidth: .infinity, alignment: .leading).padding(.bottom, AppSpace.s1)
                            .accessibilityLabel("Saved names").accessibilityAddTraits(.isHeader)
                            .accessibilityIdentifier("echo.person.saved-heading")
                        if model.loadingSpeakerNames { ProgressView("Loading names…") }
                        else if let error = model.speakerNamesError {
                            Text(error).font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                            Button("Try again") { Task { await model.findSpeakerNames(draft) } }.buttonStyle(TextButtonStyle())
                        } else if model.savedSpeakerNames.isEmpty {
                            Text(trimmedName.isEmpty ? String(localized: "Names you add will appear here.") : String(localized: "No saved names match."))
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
                        Button(model.savingSpeaker ? String(localized: "Saving…") : String(localized: "Save")) { save(trimmedName) }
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
