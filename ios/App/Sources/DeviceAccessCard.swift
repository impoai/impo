import SwiftUI

/// The same permission entry point is used in onboarding and Connections.
struct DeviceAccessCard: View {
    @Environment(AppModel.self) private var model
    let kind: String

    private var enabled: Bool {
        switch kind {
        case "calendar": model.calendarEnabled
        case "reminders": model.remindersEnabled
        default: model.contactsEnabled
        }
    }
    private var busy: Bool {
        let data = model.deviceData
        switch kind {
        case "calendar": return data.isRequestingCalendarAccess
        case "reminders": return data.isRequestingRemindersAccess
        default: return data.isRequestingContactsAccess
        }
    }
    private var permissionAvailable: Bool {
        switch kind {
        case "calendar": model.deviceData.canReadCalendar
        case "reminders": model.deviceData.canUseReminders
        default: model.deviceData.canReadContacts
        }
    }
    private var status: String {
        if !enabled && permissionAvailable { return String(localized: "Not enabled in Impo · permission available") }
        switch kind {
        case "calendar": return model.deviceData.calendarStatus
        case "reminders": return model.deviceData.remindersStatus
        default: return model.deviceData.contactsStatus
        }
    }
    private var title: String {
        switch kind {
        case "calendar": String(localized: "Apple Calendar")
        case "reminders": String(localized: "Apple Reminders")
        default: String(localized: "Apple Contacts")
        }
    }
    private var symbol: String {
        switch kind {
        case "calendar": "calendar"
        case "reminders": "checklist"
        default: "person.crop.circle"
        }
    }
    private var summary: String {
        switch kind {
        case "calendar": String(localized: "Read events to help plan your day. Impo does not create or change events.")
        case "reminders": String(localized: "Read your reminders, and add one when you ask. Impo does not change or delete existing reminders.")
        default: String(localized: "Look up people you ask about. Impo does not change your contacts.")
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            HStack(spacing: AppSpace.s3) {
                ImpoIcon(symbol, size: 20).foregroundStyle(InstantStyle.iconStrong)
                    .frame(width: 42, height: 42)
                    .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
                Text(title).font(AppFont.h3)
                Spacer()
                if busy { ProgressView().controlSize(.small).tint(InstantStyle.forest) }
            }
            Text(summary)
                .font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                .fixedSize(horizontal: false, vertical: true)
            StatusLine(text: status, tone: enabled ? .normal : .muted)
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("connection.\(kind).status")
            ViewThatFits(in: .horizontal) {
                HStack(spacing: AppSpace.s4) { accessActions }
                VStack(alignment: .leading, spacing: AppSpace.s2) { accessActions }
            }
        }
        .foregroundStyle(InstantStyle.ink)
        .padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading)
        .paperSurface()
    }

    @ViewBuilder private var accessActions: some View {
        Button(enabled ? String(localized: "Review access") : String(localized: "connections.connect", defaultValue: "Connect")) {
            Task { await model.connectDeviceData(kind) }
        }
        .buttonStyle(SecondaryButtonStyle()).fixedSize()
        .disabled(busy)
        .accessibilityIdentifier("connection.\(kind)")
        if enabled {
            Button("Disconnect") { model.disconnectDeviceData(kind) }
                .font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                .frame(minHeight: 44).buttonStyle(.plain).disabled(busy)
                .accessibilityIdentifier("connection.\(kind).disconnect")
        }
    }
}
