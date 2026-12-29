import SwiftUI
import InstantClient

struct HomeAsk {
    let voice: VoiceInput
    let open: () -> Void
    let type: () -> Void
    let ask: @MainActor (String) throws -> Void
    let keep: @MainActor (String) -> Void
}

struct HomeAskBar: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @AppStorage("composer.inputMode") private var inputMode = "text"
    @State private var place = ComposerPlace()
    let ask: HomeAsk
    let dock: ComposerPlace

    var body: some View {
        let draft = model.groupDraft(nil, active: false)
        HStack(spacing: 3) {
            HoldBarLabel(caption: HoldBarText.agent, agent: true)
                .gesture(ComposerHoldGesture(enabled: true, immediate: true, voice: ask.voice) { hold($0) })
                .accessibilityElement()
                .accessibilityAddTraits(.isButton)
                .accessibilityAction { hold() }
                .accessibilityLabel(HoldBarText.agent)
                .accessibilityHint("Release to send. Slide up and left to cancel, or up and right to turn it into text.")
                .accessibilityIdentifier("home.ask.voice")
            ComposerModeButton(toVoice: false, onForest: true, identifier: "home.ask") {
                inputMode = "text"
                ask.type()
            }
            .overlay(alignment: .topTrailing) {
                if draft != nil {
                    Circle().fill(InstantStyle.attention).frame(width: 9, height: 9).padding(3).allowsHitTesting(false)
                }
            }
            .accessibilityValue(draft ?? "")
        }
        .padding(8)
        .modifier(ComposerSurface(agent: true, speaks: true, holding: ask.voice.stage == .holding))
        .background(place.allowsHitTesting(false).accessibilityHidden(true))
        .accessibilityElement(children: .contain).accessibilityIdentifier("home.ask")
    }

    private func hold(_ press: UILongPressGestureRecognizer? = nil) {
        guard let window = VoiceHoldWindow(composer: place.view, dock: dock.view, press: press) else { return }
        let account = model.accountScope
        guard !model.useLiveBackend || account != nil else {
            ask.voice.notice = String(localized: "Your account is reconnecting. Try again in a moment.")
            return
        }
        let name = "chat|" + (account.map { $0 + AppModel.ownerSuffix(nil) } ?? (model.useLiveBackend ? "signed-out" : "local"))
        ask.voice.hold(.init(dictation: model.dictation, isCurrent: { model.accountScope == account && !model.familyOnly }, sendClip: nil,
                             sendText: { try ask.ask($0) }, place: { ask.keep($0) }, window: window),
                       name: name, echoActive: listening.isListening, assistantName: model.assistantName, live: model.useLiveBackend)
    }
}

struct HomeAskNotice: View {
    @Bindable var voice: VoiceInput

    var body: some View {
        if let notice = voice.notice {
            HStack(alignment: .center, spacing: 8) {
                Text(notice).font(AppFont.meta).fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 8)
                Button { voice.notice = nil } label: { ImpoIcon("xmark").frame(width: 44, height: 44) }
                    .accessibilityLabel("Dismiss voice notice")
            }
            .foregroundStyle(InstantStyle.muted).padding(.leading, 14).padding(.trailing, 4).frame(minHeight: 44)
            .paperSurface(cornerRadius: AppRadii.lg)
            .accessibilityElement(children: .contain).accessibilityIdentifier("home.ask.notice")
        }
    }
}

struct HomeImpoBubble: View {
    @Environment(AppModel.self) private var model
    let open: () -> Void

    var body: some View {
        if let words {
            Button { Haptics.tap(); open() } label: {
                Text(words).font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink)
                    .lineLimit(2).multilineTextAlignment(.leading)
                    .padding(.horizontal, 14).padding(.vertical, 9)
                    .background { ImpoBubbleShape().fill(InstantStyle.card).shadow(color: InstantStyle.floatShadow, radius: 8, y: 4) }
                    .overlay { ImpoBubbleShape().stroke(InstantStyle.border, lineWidth: 1).allowsHitTesting(false) }
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressStyle())
            .accessibilityLabel(model.assistantName + ", " + words)
            .accessibilityIdentifier("home.ask.message")
            .transition(.scale(scale: 0.96, anchor: .bottomLeading).combined(with: .opacity))
        }
    }

    private var words: String? {
        let unread = ReadStateRules.space(model.readState.spaces, owner: nil)
        guard let unread, unread.chatUnread > 0, let last = model.groupLastMessage(nil, read: unread) else { return nil }
        let outgoing = model.groupPreviewScope(nil).map { model.groupOutgoingPreviews(nil, scope: $0) } ?? []
        let text = GroupPreview.projected(last, outgoing: outgoing, personal: true, viewerID: model.groupPreviewViewerID)?.text
        return text?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfBlank
    }
}

private extension String {
    var nilIfBlank: String? { isEmpty ? nil : self }
}

private struct ImpoBubbleShape: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path(roundedRect: rect, cornerRadius: min(18, rect.height / 2), style: .continuous)
        var tail = Path()
        let x = rect.minX + 26
        tail.move(to: CGPoint(x: x - 8, y: rect.maxY - 1))
        tail.addLine(to: CGPoint(x: x + 8, y: rect.maxY - 1))
        tail.addLine(to: CGPoint(x: x, y: rect.maxY + 7))
        tail.closeSubpath()
        path = path.union(tail)
        return path
    }
}
