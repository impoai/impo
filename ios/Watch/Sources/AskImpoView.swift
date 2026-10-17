import SwiftUI

struct AskImpoView: View {
    @Environment(WatchSessionModel.self) private var session

    var body: some View {
        ScrollView {
            VStack(spacing: 12) {
                if let recording = session.questionRecording {
                    FeatureMark(feature: .impo)
                    Text(recording.createdAt, style: .timer)
                        .font(.system(.title, design: .rounded)).monospacedDigit()
                    Text("Listening…").font(.headline)
                        .accessibilityIdentifier("watch.question.recording")
                    Button { session.finishQuestion() } label: {
                        Label("Send", systemImage: "stop.fill").frame(maxWidth: .infinity)
                    }.accessibilityIdentifier("watch.question.send")
                } else if session.questionStarting {
                    ProgressView("Starting microphone…")
                } else {
                    let record = session.questions.first
                    let sent = record?.acceptedAt != nil
                    if sent {
                        Image(systemName: "checkmark.circle").font(.title)
                    } else {
                        FeatureMark(feature: .impo)
                    }
                    Text(session.questionStatusTitle)
                        .font(.headline).multilineTextAlignment(.center)
                        .accessibilityIdentifier("watch.question.status." + (record?.id ?? "empty"))
                    if record?.isPending == true {
                        Text(session.questionStatusDetail).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
                        if session.canRetryQuestion {
                            Button("Retry send") { session.refreshQuestions() }
                                .accessibilityIdentifier("watch.question.retry")
                        }
                    }
                    Button { session.openQuestion() } label: {
                        Label("Speak again", systemImage: "mic.fill").frame(maxWidth: .infinity)
                    }.accessibilityIdentifier("watch.question.again")
                }
                if let error = session.questionError {
                    Text(error).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                Text(session.questionRecording != nil ? "Up to 2 minutes. Tap Send when done." : "Only your latest unsent voice message is kept.")
                    .font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }.padding(.horizontal, 4)
        }
        .navigationTitle("Ask Impo")
        .onAppear { session.refreshQuestions(); session.startQuestionIfRequested() }
        .onDisappear { session.finishQuestion() }
    }
}
