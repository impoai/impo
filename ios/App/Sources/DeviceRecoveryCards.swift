import SwiftUI
import InstantClient

/// A device request under the reply whose device read timed out. Showing it never executes it.
struct DeviceRequestLine: View {
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var phase
    let recovery: DeviceRecovery
    @State private var reviewConnection: String?

    private var model: DeviceRecoveriesModel { app.deviceRecoveries }

    var body: some View {
        let wrongDevice = model.deviceID.map { $0 != recovery.deviceId } ?? false
        let busy = model.changingID != nil || app.preparingDeviceRecoveryID != nil
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            HStack(alignment: .firstTextBaseline, spacing: 7) {
                Circle().fill(recovery.status == .running ? InstantStyle.forest : InstantStyle.attention)
                    .frame(width: 6, height: 6).alignmentGuide(.firstTextBaseline) { $0[.bottom] - 1 }
                    .accessibilityHidden(true)
                Text("\(recovery.title) · \(status(wrongDevice: wrongDevice))")
                    .font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("deviceRecovery.status.\(recovery.id)")
                if model.changingID == recovery.id || app.preparingDeviceRecoveryID == recovery.id {
                    ProgressView().controlSize(.mini).accessibilityLabel("Updating device request")
                }
            }
            if let error = model.actionErrors[recovery.id] {
                Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("deviceRecovery.error.\(recovery.id)")
            }
            HStack(spacing: AppSpace.s4) { actions(wrongDevice: wrongDevice, busy: busy) }
                .font(AppFont.meta.weight(.semibold)).padding(.leading, 13)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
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

    @ViewBuilder private func actions(wrongDevice: Bool, busy: Bool) -> some View {
        let unconfirmed = model.hasUnconfirmedContinuation(recovery)
        if recovery.status == .pending || unconfirmed {
            Button { Task { await app.continueDeviceRecovery(recovery) } } label: { label(unconfirmed ? "Retry Continue" : "Continue") }
                .foregroundStyle(InstantStyle.forest)
                .disabled(wrongDevice || busy || phase != .active || (app.isThinking && !unconfirmed) || app.isSending || app.hasPendingChatInput)
                .opacity(wrongDevice || busy || (app.isThinking && !unconfirmed) ? 0.45 : 1)
                .accessibilityIdentifier("deviceRecovery.continue.\(recovery.id)")
            if model.deviceID == recovery.deviceId, !app.deviceRecoveryCapabilityAvailable(recovery), let kind = connection(recovery.toolName) {
                Button { reviewConnection = kind } label: { label("Review access") }
                    .foregroundStyle(InstantStyle.ink).disabled(busy)
                    .accessibilityIdentifier("deviceRecovery.access.\(recovery.id)")
            }
        }
        Button { Task { await model.cancel(recovery) } } label: { label("Cancel") }
            .foregroundStyle(InstantStyle.muted)
            .disabled(busy || phase != .active)
            .accessibilityIdentifier("deviceRecovery.cancel.\(recovery.id)")
    }

    /// Text buttons keep a 44-point touch target without a card around them.
    private func label(_ title: String) -> some View {
        Text(title).frame(minHeight: 44).contentShape(Rectangle())
    }

    private func status(wrongDevice: Bool) -> String {
        if model.hasUnconfirmedContinuation(recovery) { return "Continue wasn't confirmed" }
        if recovery.status == .running { return "Continuing…" }
        if wrongDevice { return "Continue on the device that made this request" }
        return app.isThinking ? "Ready after the current reply" : "Waiting for your iPhone"
    }

    private func connection(_ toolName: String) -> String? {
        switch toolName {
        case "ios_get_health_summary", "impo_get_health_summary": "health"
        case "ios_list_calendar_events", "impo_list_calendar_events": "calendar"
        case "impo_list_reminders": "reminders"
        case "impo_search_contacts": "contacts"
        default: nil
        }
    }
}
