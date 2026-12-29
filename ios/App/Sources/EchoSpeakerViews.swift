import SwiftUI
import InstantClient

struct EchoSpeakerTranscript: View {
    let segment: ListeningSegment
    let saved: (ListeningSegment) -> Void
    @Environment(ListeningModel.self) private var listening
    @State private var editing = false
    @State private var saving = false
    @State private var error: String?
    private var review: EchoSpeakerReview { segment.speakerReview ?? .init() }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            if !segment.speakerIDs.isEmpty, segment.speakerReview != nil {
                VStack(alignment: .leading, spacing: AppSpace.s2) {
                    HStack {
                        Text(review.status == "confirmed" ? String(localized: "Your voice is selected") : review.status == "not_present" ? String(localized: "You are not in this Rewind") : String(localized: "Which voice is yours?"))
                            .font(AppFont.h3)
                        Spacer(minLength: 8)
                        Button(review.status == "unconfirmed" ? String(localized: "Choose") : String(localized: "Change")) { editing = true }
                            .font(AppFont.button).foregroundStyle(InstantStyle.onForest)
                            .padding(.horizontal, AppSpace.s4).frame(minHeight: 44)
                            .background(InstantStyle.forest, in: Capsule())
                            .accessibilityIdentifier("echo.speakers.edit")
                    }
                    Text(review.status == "confirmed"
                         ? String(localized: "Only your selected speech can be used in memories and Moments. You can exclude individual passages below.")
                         : String(localized: "This Rewind is not used in memories or Moments until you confirm your voice."))
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    Text("Speaker labels apply only to this Rewind. The full transcript stays in Rewind.")
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }.padding(AppSpace.s5).paperSurface()
            }
            if let error { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.accent).accessibilityIdentifier("echo.speakers.error") }
            if let turns = segment.utterances, !turns.isEmpty {
                ForEach(turns) { turn in
                    let isSelf = review.status == "confirmed" && turn.speaker.map { review.selfSpeakerIds.contains($0) } == true
                    let included = review.includes(turn)
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        HStack {
                            EchoSpeakerBadge(label: segment.speakerLabel(turn.speaker) + (isSelf ? String(localized: " · You") : ""))
                            Spacer(minLength: 8)
                            if isSelf {
                                Button(included ? String(localized: "Exclude") : String(localized: "Include")) { exclude(turn, included: included) }
                                    .font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.forest).frame(minHeight: 44)
                                    .accessibilityLabel("\(included ? String(localized: "Exclude") : String(localized: "Include")) passage \(turn.id) in personal memories")
                                    .accessibilityIdentifier("echo.speakers.\(turn.id).toggle")
                            }
                        }
                        Text(turn.text).font(AppFont.body).lineSpacing(9).textSelection(.enabled)
                        if isSelf && !included { Text("Excluded from memories and Moments").font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }
            } else {
                Text(segment.displayTranscript).font(AppFont.body).lineSpacing(9).textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading).accessibilityIdentifier("listening.full-transcript")
                if segment.status == "transcribed", !segment.transcript.isEmpty {
                    Text(segment.speakerReview == nil ? String(localized: "Speaker labels are not available for this Rewind.")
                         : String(localized: "Speaker labels are not available. This Rewind is not used in memories or Moments."))
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                }
            }
        }.disabled(saving)
            .sheet(isPresented: $editing) { EchoSpeakerEditor(segment: segment, saved: saved).swipeToDismiss() }
    }

    private func exclude(_ turn: EchoUtterance, included: Bool) {
        var value = review
        if included { value.excludedUtteranceIds.append(turn.id) }
        else { value.excludedUtteranceIds.removeAll { $0 == turn.id } }
        saving = true; error = nil
        Task {
            defer { saving = false }
            do { saved(try await listening.reviewSpeakers(segment, review: value)) }
            catch is CancellationError { }
            catch {
                await listening.refreshRecording(segment.id)
                self.error = String(localized: "Couldn't save this change. This Rewind has been refreshed; please try again.")
            }
        }
    }
}

struct EchoSpeakerEditor: View {
    let segment: ListeningSegment
    let saved: (ListeningSegment) -> Void
    @Environment(ListeningModel.self) private var listening
    @Environment(\.dismiss) private var dismiss
    @State private var review: EchoSpeakerReview
    @State private var saving = false
    @State private var error: String?
    @State private var needsRefresh = false

    init(segment: ListeningSegment, saved: @escaping (ListeningSegment) -> Void) {
        self.segment = segment; self.saved = saved
        _review = State(initialValue: segment.speakerReview ?? .init())
    }
    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s4) {
                    Text("Speaker labels can be wrong. Check the passages before choosing your voice. If your voice was split into more than one speaker, select each one.")
                        .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    ForEach(Array(segment.speakerIDs.enumerated()), id: \.element) { index, speaker in
                        let selected = review.status == "confirmed" && review.selfSpeakerIds.contains(speaker)
                        Button {
                            if selected { review.selfSpeakerIds.removeAll { $0 == speaker } }
                            else { review.selfSpeakerIds.append(speaker) }
                            review.status = review.selfSpeakerIds.isEmpty ? "unconfirmed" : "confirmed"
                            if review.status != "confirmed" { review.excludedUtteranceIds = [] }
                        } label: {
                            VStack(alignment: .leading, spacing: AppSpace.s3) {
                                HStack(spacing: AppSpace.s3) {
                                    ImpoIcon(selected ? "square-check" : "square", size: 22)
                                        .foregroundStyle(selected ? InstantStyle.forest : InstantStyle.icon)
                                    Text(segment.speakerLabel(speaker)).font(AppFont.h3)
                                    Spacer()
                                    Text(selected ? String(localized: "This is me") : String(localized: "Select")).font(AppFont.ui)
                                        .foregroundStyle(selected ? InstantStyle.forest : InstantStyle.muted)
                                }
                                ForEach(Array((segment.utterances ?? []).filter { $0.speaker == speaker }.prefix(2))) { turn in
                                    Text(turn.text).font(AppFont.body).lineSpacing(5).lineLimit(4).multilineTextAlignment(.leading)
                                }
                            }.padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading)
                                .paperSurface()
                                .overlay(RoundedRectangle(cornerRadius: AppRadii.xl, style: .continuous)
                                    .strokeBorder(selected ? InstantStyle.forest.opacity(0.7) : .clear, lineWidth: 1.5))
                        }.buttonStyle(.plain).accessibilityIdentifier("echo.speakers.option.\(index)")
                            .accessibilityAddTraits(selected ? .isSelected : [])
                    }
                    choice(String(localized: "Not sure"), status: "unconfirmed", identifier: "unknown")
                    choice(String(localized: "None of these is me"), status: "not_present", identifier: "none")
                    Text("Only confirmed speech is eligible for personal memories and Moments. Changing your choice withdraws memories and Moments posts that relied on the previous choice. The full transcript remains in Rewind.")
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    if let error { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.accent).accessibilityIdentifier("echo.speakers.error") }
                }.padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s5).disabled(saving || needsRefresh)
            }.background(InstantStyle.paper)
                .navigationTitle("Your voice").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(saving) }
                    ToolbarItem(placement: .confirmationAction) {
                        Button(saving ? String(localized: "Saving…") : String(localized: "Save")) {
                            saving = true; error = nil
                            Task {
                                defer { saving = false }
                                do { saved(try await listening.reviewSpeakers(segment, review: review)); dismiss() }
                                catch is CancellationError { dismiss() }
                                catch {
                                    await listening.refreshRecording(segment.id)
                                    needsRefresh = true
                                    self.error = String(localized: "Couldn't save your choice. Close this sheet and try again with the refreshed Rewind.")
                                }
                            }
                        }.disabled(saving || needsRefresh).accessibilityIdentifier("echo.speakers.save")
                    }
                }
        }.tint(InstantStyle.forest).interactiveDismissDisabled(saving)
    }
    private func choice(_ title: String, status: String, identifier: String) -> some View {
        Button {
            review.status = status; review.selfSpeakerIds = []; review.excludedUtteranceIds = []
        } label: {
            ImpoLabel(title, icon: review.status == status ? "checkmark.circle.fill" : "circle")
                .font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(RowPressStyle()).accessibilityIdentifier("echo.speakers.\(identifier)")
    }
}
