import SwiftUI
import InstantClient

/// Original words have their own reading surface, separate from the generated Note.
struct EchoTranscriptReader: View {
    let model: EchoNotesModel
    let id: String
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s6) {
                if let session = model.selectedSession, session.id == id {
                    Text(model.selected?.title ?? session.title ?? "Rewind").font(AppFont.h1)
                        .fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
                    EchoPeopleView(model: model)
                    if !(session.failedBatchIds ?? []).isEmpty {
                        Button(model.retryingTranscription ? "Retrying…" : "Retry transcription") { Task { await model.retryTranscription() } }
                            .buttonStyle(SecondaryButtonStyle()).disabled(model.retryingTranscription)
                    }
                    EchoTranscription(session: session)
                }
                if let error = model.detailError { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
            }.frame(maxWidth: 680, alignment: .leading).padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s4).padding(.bottom, AppSpace.s6).frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively).scrollIndicators(.hidden)
        .background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
        .navigationTitle("Transcript").navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden()
        .toolbar { ToolbarItem(placement: .topBarLeading) { Button { dismiss() } label: { ImpoIcon("arrow-left", size: 19) }.accessibilityLabel("Back").accessibilityIdentifier("echo.transcript.back") } }
        .refreshable { await model.open(id) }
        .accessibilityIdentifier("echo.transcript.reader")
    }
}
