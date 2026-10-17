import SwiftUI
import InstantClient

/// A real hold across the composer. Taps continue to the text view/buttons;
/// recognition cancels their touch and tracks the finger until release.
struct ComposerHoldGesture: UIGestureRecognizerRepresentable {
    var enabled: Bool
    var onBegan: () -> Void
    var onMoved: (Bool) -> Void
    var onEnded: () -> Void
    var onCancelled: () -> Void

    func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

    func makeUIGestureRecognizer(context: Context) -> UILongPressGestureRecognizer {
        let recognizer = UILongPressGestureRecognizer()
        recognizer.minimumPressDuration = 0.35
        recognizer.allowableMovement = 12
        recognizer.cancelsTouchesInView = true
        recognizer.isEnabled = enabled
        return recognizer
    }

    func updateUIGestureRecognizer(_ recognizer: UILongPressGestureRecognizer, context: Context) {
        recognizer.isEnabled = enabled
    }

    func handleUIGestureRecognizerAction(_ recognizer: UILongPressGestureRecognizer, context: Context) {
        // Window coordinates remain stable when dismissing the keyboard moves the dock.
        let y = recognizer.location(in: nil).y
        switch recognizer.state {
        case .began:
            context.coordinator.originY = y
            onBegan()
        case .changed:
            onMoved(y - context.coordinator.originY < -65)
        case .ended:
            onMoved(y - context.coordinator.originY < -65)
            onEnded()
        case .cancelled, .failed:
            onCancelled()
        default:
            break
        }
    }

    final class Coordinator {
        var originY: CGFloat = 0
    }
}

/// Hold-to-talk state for one composer: recording, slide-to-cancel, the overlay and notices.
/// Each screen owns one and decides what a finished clip becomes.
@MainActor @Observable
final class VoiceInput {
    var active = ProcessInfo.processInfo.arguments.contains("--voice-preview")
    var cancelled = false
    var notice: String?
    /// A released clip is being delivered, e.g. turned into text for a task.
    private(set) var transcribing = false
    @ObservationIgnored private var blocked = false
    @ObservationIgnored private var completion: Task<Void, Never>?
    @ObservationIgnored private let cancelFeedback = UISelectionFeedbackGenerator()

    static let didNotCatch = "Didn't catch that. Hold the input field while you speak, then release."

    func begin(_ dictation: VoiceDictation, echoActive: Bool, assistantName: String) {
        notice = nil
        guard dictation.phase == .idle, completion == nil else { blocked = true; return }
        if echoActive {
            blocked = true
            notice = "Rewind is using the microphone. Stop Rewind to talk to \(assistantName)."
            return
        }
        active = true
        cancelled = false
        cancelFeedback.prepare()
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        dictation.begin()
    }

    func move(cancel: Bool) {
        guard active, cancel != cancelled else { return }
        cancelled = cancel
        cancelFeedback.selectionChanged()
        cancelFeedback.prepare()
    }

    func end(_ dictation: VoiceDictation, deliver: @escaping @MainActor (VoiceClip) async throws -> Void) {
        if blocked { blocked = false; return }
        guard active else { return }
        let wasCancelled = cancelled
        active = false
        cancelled = false
        if wasCancelled { dictation.cancel(); return }
        completion = Task {
            defer { completion = nil; transcribing = false }
            switch await dictation.finish() {
            case .clip(let clip):
                guard !Task.isCancelled else { return }
                transcribing = true
                do { try await deliver(clip) }
                catch { if !Task.isCancelled, let message = Self.message(for: error) { notice = message } }
            case .empty: if !Task.isCancelled { notice = Self.didNotCatch }
            case .unavailable(let message): if !Task.isCancelled { notice = message }
            }
        }
    }

    /// Stops this composer's recording or delivery; another composer's recording is left alone.
    func cancel(_ dictation: VoiceDictation) {
        let owned = active || completion != nil
        completion?.cancel()
        completion = nil
        active = false
        cancelled = false
        blocked = false
        transcribing = false
        if owned { dictation.cancel() }
    }

    static func message(for error: any Error) -> String? {
        if error is CancellationError { return nil }
        if (error as? InstantAPIError)?.code == "empty_transcript" { return didNotCatch }
        if let error = error as? VoiceTranscriptionError { return error.errorDescription }
        return "Couldn't transcribe that. Check your connection and try again."
    }
}

/// The one message composer used by Chat, new tasks and task conversations: attach, native
/// multiline text, and a voice button that becomes Send once there is text. Holding the empty
/// input or voice control records; sliding up cancels. The attachment menu has its own touch target.
/// A problem with what the user is sending, shown inside the composer.
struct ComposerNotice {
    struct Action { let title: String; let run: () -> Void }
    let text: String
    var action: Action?
}

/// Connection trouble as one thin line above the composer. Reload only re-reads; it never resends.
struct ConversationConnectionLine: View {
    let state: ChatConnection
    let reload: () -> Void
    var body: some View {
        HStack(spacing: AppSpace.s2) {
            if state == .reconnecting {
                ProgressView().controlSize(.mini)
                Text("Reconnecting…")
            } else {
                Text("Can't reach Impo")
                Button(action: reload) { Text("Reload").frame(minHeight: 44).contentShape(Rectangle()) }
                    .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.ink)
                    .accessibilityIdentifier("chat.connection.reload")
            }
        }
        .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
        .frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 14)
        .accessibilityElement(children: .contain).accessibilityIdentifier("chat.connection")
    }
}

/// "Reply stopped" or "Reply failed" under a reply that ended without finishing.
struct ReplyStatusLine: View {
    let text: String
    var body: some View {
        Text(text).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            .accessibilityIdentifier("reply.status")
    }
}

struct ChatComposer: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(\.scenePhase) private var phase
    @Binding var text: String
    @Binding var focused: Bool
    @Binding var attachments: [UploadedAttachment]
    let placeholder: String
    /// Accessibility prefix: `<identifier>.input`, `.voice`, `.send`, `.voice.notice`.
    var identifier = "chat"
    var sendDisabled = false
    /// Shows "Transcribing…" while a clip becomes composer text or a new task.
    var showsTranscribing = true
    /// A problem with what is being sent, with an optional action such as Retry.
    var notice: ComposerNotice?
    let voice: VoiceInput
    let onSend: () -> Void
    let onClip: @MainActor (VoiceClip) async throws -> Void
    @State private var attachmentBlocked = false

    var body: some View {
        VStack(spacing: 10) {
            if let notice {
                HStack(alignment: .center, spacing: 8) {
                    Text(notice.text).font(AppFont.meta).fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 8)
                        .accessibilityIdentifier("\(identifier).notice")
                    if let action = notice.action {
                        Button(action: action.run) { Text(action.title).frame(minHeight: 44).padding(.horizontal, 10).contentShape(Rectangle()) }
                            .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.ink)
                            .accessibilityIdentifier("\(identifier).notice.action")
                    }
                }.foregroundStyle(InstantStyle.muted).padding(.leading, 14).padding(.trailing, 4).frame(minHeight: 44)
                    .paperSurface(cornerRadius: AppRadii.lg, shadow: false)
            }
            if let notice = voice.notice ?? (showsTranscribing && voice.transcribing ? "Transcribing…" : nil) {
                HStack(alignment: .center, spacing: 8) {
                    Text(notice).font(AppFont.meta).fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 8)
                        .accessibilityIdentifier("\(identifier).voice.notice")
                    if voice.notice != nil {
                        Button { voice.notice = nil } label: { ImpoIcon("xmark").frame(width: 44, height: 44) }
                            .accessibilityLabel("Dismiss voice notice")
                    }
                }.foregroundStyle(InstantStyle.muted).padding(.leading, 14).padding(.trailing, 4).frame(minHeight: 44)
                    .paperSurface(cornerRadius: AppRadii.lg, shadow: false)
            }
            AttachmentPicker(files: $attachments, blocked: $attachmentBlocked, disabled: sendDisabled, identifier: "\(identifier).attachments.add") { button in
                row(attachmentButton: button)
            }
        }
        .onChange(of: phase) { _, phase in
            if phase == .background || (phase == .inactive && model.dictation.phase != .starting) { voice.cancel(model.dictation) }
        }
        .onDisappear { voice.cancel(model.dictation) }
    }

    private var isEmpty: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && attachments.isEmpty }

    /// Keep attachment, input and voice/send on one row. The input still grows for a long draft.
    /// Hold-to-talk excludes the attachment picker so its menu keeps native touch handling.
    private func row(attachmentButton: AttachmentButton) -> some View {
        HStack(spacing: 3) {
            attachmentButton
            HStack(spacing: 9) {
                ComposerTextView(text: $text, focused: $focused, identifier: "\(identifier).input", onSend: { if !sendDisabled && !attachmentBlocked { onSend() } })
                    .overlay(alignment: .leading) {
                        if text.isEmpty {
                            Text(placeholder).font(AppFont.ui).foregroundStyle(InstantStyle.tertiary).lineLimit(1)
                                .allowsHitTesting(false)
                        }
                    }
                if isEmpty {
                    ImpoIcon("mic", size: 20)
                        .frame(width: 44, height: 44)
                        .background(InstantStyle.secondary, in: Circle())
                        .foregroundStyle(InstantStyle.iconStrong).contentShape(Rectangle())
                        .accessibilityElement().accessibilityLabel("Hold to talk")
                        .accessibilityHint("Release to send. Slide up to cancel.")
                        .accessibilityIdentifier("\(identifier).voice")
                        .accessibilityAddTraits(.isButton)
                } else {
                    Button(action: onSend) {
                        ImpoIcon("arrow.up", size: 20)
                            .frame(width: 44, height: 44)
                            .background(InstantStyle.forest, in: Circle())
                            .foregroundStyle(InstantStyle.onForest)
                    }.frame(width: 44, height: 44).disabled(sendDisabled || attachmentBlocked)
                        .accessibilityLabel("Send message").accessibilityIdentifier("\(identifier).send")
                }
            }
            .gesture(ComposerHoldGesture(enabled: text.isEmpty && attachments.isEmpty && !attachmentBlocked && !sendDisabled,
                onBegan: {
                    focused = false
                    voice.begin(model.dictation, echoActive: listening.isListening, assistantName: model.assistantName)
                },
                onMoved: { voice.move(cancel: $0) },
                onEnded: { voice.end(model.dictation, deliver: onClip) },
                onCancelled: { voice.cancel(model.dictation) }))
        }
        .padding(8)
        .foregroundStyle(InstantStyle.iconStrong)
        .background {
            RoundedRectangle(cornerRadius: 24, style: .continuous).fill(InstantStyle.paperElevated)
                .shadow(color: InstantStyle.edgeShadow, radius: 1, y: 1)
                .shadow(color: InstantStyle.farShadow, radius: 7, y: 5)
        }
        .contentShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(InstantStyle.borderStrong, lineWidth: 1).allowsHitTesting(false))
    }
}

/// Full-width recording feedback above the composer while a hold is active.
struct VoiceOverlay: View {
    @Environment(AppModel.self) private var model
    @ScaledMetric(relativeTo: .body) private var fadeHeight = 360.0
    let voice: VoiceInput

    var body: some View {
        if voice.active { overlay.transition(.opacity) }
    }

    private var overlay: some View {
        let preview = ProcessInfo.processInfo.arguments.contains("--voice-preview")
        let levels = preview ? (0..<40).map { 0.25 + 0.6 * abs(sin(Double($0) * 0.55)) } : model.dictation.levels
        let cancelled = voice.cancelled
        let base = cancelled ? InstantStyle.voiceCancelBase : InstantStyle.voiceBase
        let glow = cancelled ? InstantStyle.voiceCancelGlow : InstantStyle.voiceGlow
        return ZStack(alignment: .bottom) {
            // Recording color fades into the conversation without a white backing surface.
            ZStack {
                LinearGradient(stops: [
                    .init(color: base.opacity(0), location: 0),
                    .init(color: base.opacity(0.12), location: 0.18),
                    .init(color: base.opacity(0.90), location: 0.52),
                    .init(color: base, location: 0.76),
                    .init(color: base, location: 1)
                ], startPoint: .top, endPoint: .bottom)
                GeometryReader { geometry in
                    HStack(spacing: 0) {
                        RadialGradient(colors: [glow.opacity(0.65), glow.opacity(0)],
                            center: .bottomLeading, startRadius: 0, endRadius: geometry.size.width * 0.55)
                        RadialGradient(colors: [glow.opacity(0.65), glow.opacity(0)],
                            center: .bottomTrailing, startRadius: 0, endRadius: geometry.size.width * 0.55)
                    }
                }
            }
            .frame(height: fadeHeight).frame(maxWidth: .infinity)
            .ignoresSafeArea(edges: .bottom)
            .animation(.easeOut(duration: 0.15), value: cancelled)
            VStack(spacing: 18) {
                Text(cancelled ? "Release to cancel" : "Release to send · Slide up to cancel")
                    .font(AppFont.ui.weight(.medium))
                    .foregroundStyle(InstantStyle.voiceForeground)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, AppSpace.s4)
                HStack(alignment: .center, spacing: 3) {
                    ForEach(Array(levels.enumerated()), id: \.offset) { index, level in
                        Capsule().fill(InstantStyle.voiceForeground.opacity(
                            0.35 + 0.65 * min(1, Double(min(index + 1, levels.count - index)) / 5)))
                            .frame(width: 3, height: 4 + 30 * level)
                    }
                }
                .frame(height: 36)
                .animation(.easeOut(duration: 0.08), value: levels)
            }
            .padding(.bottom, 82)
        }
        .frame(maxHeight: .infinity, alignment: .bottom)
        .ignoresSafeArea(.container, edges: .bottom)
        .ignoresSafeArea(.keyboard)
        .allowsHitTesting(false)
        .accessibilityIdentifier("voice.preview")
    }
}
