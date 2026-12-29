import SwiftUI
import InstantClient

/// Only an explicit foreground tap can hand an action to another app.
struct ClientActionsView: View {
    let actions: [ClientAction]
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openURL) private var openURL
    @State private var opening: String?
    @State private var notice: String?

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            ForEach(actions) { action in
                Button { open(action) } label: {
                    HStack(spacing: AppSpace.s3) {
                        ImpoIcon(action.capability == "impo_navigate" ? "location" : action.isVideo ? "play.rectangle" : "link", size: 21).foregroundStyle(InstantStyle.iconStrong)
                            .frame(width: 42, height: 42).background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
                        VStack(alignment: .leading, spacing: AppSpace.s1) {
                            Text(action.title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                            Text(action.detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(2)
                        }.multilineTextAlignment(.leading)
                        Spacer(minLength: 8)
                        ImpoIcon("arrow.up.right", size: 18).foregroundStyle(InstantStyle.iconStrong)
                    }
                    .padding(AppSpace.s3).frame(minHeight: 64).frame(maxWidth: 360, alignment: .leading)
                    .paperSurface(cornerRadius: AppRadii.lg).contentShape(RoundedRectangle(cornerRadius: AppRadii.lg))
                }.buttonStyle(.plain).disabled(opening != nil || scenePhase != .active)
                    .accessibilityLabel("\(action.title), \(action.detail)")
                    .accessibilityHint("Opens another app or your browser")
                    .accessibilityIdentifier("message.action.\(action.capability)")
            }
            if let notice { Text(notice).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
        }
    }

    private func open(_ action: ClientAction) {
        guard scenePhase == .active, opening == nil, let url = action.targetURL else { return }
        opening = action.id; notice = nil
        // The system respects installed apps and the user's Universal Link choices.
        openURL(url) { success in
            opening = nil
            notice = success ? nil : String(localized: "Couldn't open this action. Try again.")
        }
    }
}

#if DEBUG
/// Native action acceptance uses an injected URL handler, never an external app.
struct ClientActionsFixture: View {
    @State private var opens = 0
    @State private var generation = 0
    @State private var destination = ""
    private var actions: [ClientAction] {
        [("impo_open_link", "2b30cd6c-2d20-4f3c-8e98-464974947025", ["url": JSONValue.string("https://youtu.be/example")]),
         ("impo_navigate", "4bb9138b-cbc6-4071-9d36-9ad7b675b03c", ["destination": JSONValue.string("Union Square, San Francisco"), "mode": JSONValue.string("walking")])]
            .compactMap { name, id, parameters in
                ClientAction(toolName: name, output: .object(["kind": .string("client_action"), "schemaVersion": .number(1),
                    "actionId": .string(id), "capability": .string(name), "execution": .string("device"),
                    "interaction": .string("tap"), "status": .string("ready"), "parameters": .object(parameters)]))
            }
    }
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            Text("Your next step").font(AppFont.h1)
            Text("Open the video or get walking directions when you are ready.")
            ClientActionsView(actions: actions).id(generation)
                .environment(\.openURL, OpenURLAction { url in opens += 1; destination = url.host ?? ""; return .handled })
            Text("Opened: \(opens)").accessibilityIdentifier("actions.fixture.count")
            Text(destination).accessibilityIdentifier("actions.fixture.destination")
            Button("Restore cards") { generation += 1 }.accessibilityIdentifier("actions.fixture.restore")
            Spacer()
        }.padding(AppSpace.s6).background(InstantStyle.paper)
    }
}
#endif
