import SwiftUI
import InstantClient

/// A device request under the reply whose device read timed out: a card that says what Impo
/// needs from this iPhone and offers the one action. Showing it never executes it.
struct DeviceRequestLine: View {
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var phase
    let recovery: DeviceRecovery
    @State private var reviewConnection: String?

    private var model: DeviceRecoveriesModel { app.deviceRecoveries }

    var body: some View {
        let wrongDevice = model.deviceID.map { $0 != recovery.deviceId } ?? false
        let busy = model.changingID != nil || app.preparingDeviceRecoveryID != nil
        let unconfirmed = model.hasUnconfirmedContinuation(recovery)
        let running = recovery.status == .running && !unconfirmed
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            HStack(alignment: .firstTextBaseline, spacing: 7) {
                Circle().fill(running ? InstantStyle.forest : InstantStyle.attention)
                    .frame(width: 6, height: 6).alignmentGuide(.firstTextBaseline) { $0[.bottom] - 1 }
                    .accessibilityHidden(true)
                Text(status(wrongDevice: wrongDevice, unconfirmed: unconfirmed, running: running))
                    .font(AppFont.meta.weight(.medium)).foregroundStyle(running ? InstantStyle.forest : InstantStyle.attention)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("deviceRecovery.status.\(recovery.id)")
                if model.changingID == recovery.id || app.preparingDeviceRecoveryID == recovery.id {
                    ProgressView().controlSize(.mini).accessibilityLabel("Updating device request")
                }
            }
            Text(recovery.title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                .fixedSize(horizontal: false, vertical: true)
            Text(model.actionErrors[recovery.id] ?? guidance(wrongDevice: wrongDevice, unconfirmed: unconfirmed, running: running))
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier(model.actionErrors[recovery.id] == nil ? "deviceRecovery.guidance.\(recovery.id)" : "deviceRecovery.error.\(recovery.id)")
            actions(wrongDevice: wrongDevice, busy: busy, unconfirmed: unconfirmed).padding(.top, AppSpace.s1)
        }
        .padding(AppSpace.s4)
        .frame(maxWidth: .infinity, alignment: .leading)
        .paperSurface(cornerRadius: AppRadii.lg, shadow: false)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("deviceRecovery.card.\(recovery.id)")
        .sheet(isPresented: Binding(get: { reviewConnection != nil }, set: { if !$0 { reviewConnection = nil } })) {
            NavigationStack {
                ScrollView {
                    if let kind = reviewConnection { DeviceAccessCard(kind: kind).padding(AppSpace.s4) }
                }
                .background(InstantStyle.paper)
                .navigationTitle("Review connection")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { reviewConnection = nil } } }
            }
        }
    }

    /// Continue is the card's one primary action; Cancel stays quiet beside it.
    @ViewBuilder private func actions(wrongDevice: Bool, busy: Bool, unconfirmed: Bool) -> some View {
        let offered = recovery.status == .pending || unconfirmed
        let review = offered && model.deviceID == recovery.deviceId && !app.deviceRecoveryCapabilityAvailable(recovery) ? connection(recovery.toolName) : nil
        VStack(spacing: AppSpace.s2) {
            HStack(spacing: AppSpace.s2) {
                if offered {
                    Button { Task { await app.continueDeviceRecovery(recovery) } } label: { Text(unconfirmed ? String(localized: "Retry Continue") : String(localized: "Continue")) }
                        .buttonStyle(PrimaryButtonStyle())
                        .disabled(wrongDevice || busy || phase != .active || (app.isThinking && !unconfirmed))
                        .accessibilityIdentifier("deviceRecovery.continue.\(recovery.id)")
                }
                Button { Task { await model.cancel(recovery) } } label: { Text("Cancel") }
                    .buttonStyle(TextButtonStyle())
                    .fixedSize(horizontal: offered, vertical: false)
                    .disabled(busy || phase != .active)
                    .accessibilityIdentifier("deviceRecovery.cancel.\(recovery.id)")
            }
            if let kind = review {
                Button { reviewConnection = kind } label: { Text("Review access") }
                    .buttonStyle(SecondaryButtonStyle()).disabled(busy)
                    .accessibilityIdentifier("deviceRecovery.access.\(recovery.id)")
            }
        }
    }

    private func status(wrongDevice: Bool, unconfirmed: Bool, running: Bool) -> String {
        if unconfirmed { return String(localized: "Continue wasn't confirmed") }
        if running { return String(localized: "Continuing…") }
        if wrongDevice { return String(localized: "Needs the device that asked") }
        return app.isThinking ? String(localized: "Ready after this reply") : String(localized: "Needs your iPhone")
    }

    /// One sentence that says what happened and what the tap does.
    private func guidance(wrongDevice: Bool, unconfirmed: Bool, running: Bool) -> String {
        if unconfirmed { return String(localized: "Retry sends it once.") }
        if running { return String(localized: "Impo is reading it now. The result appears here.") }
        if wrongDevice { return String(localized: "Open Impo on the device that made this request to continue.") }
        if app.isThinking { return String(localized: "Tap Continue once the current reply finishes.") }
        return String(localized: "This read timed out on your iPhone. Tap Continue to run it now.")
    }

    private func connection(_ toolName: String) -> String? {
        switch toolName {
        case "impo_list_calendar_events": "calendar"
        case "impo_list_reminders": "reminders"
        case "impo_search_contacts": "contacts"
        default: nil
        }
    }
}
