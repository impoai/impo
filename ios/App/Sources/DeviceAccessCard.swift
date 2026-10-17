import SwiftUI

/// The same permission entry point is used in onboarding and Connections.
struct DeviceAccessCard: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.openURL) private var openURL
    let kind: String

    private var enabled: Bool {
        switch kind {
        case "calendar": model.calendarEnabled
        case "reminders": model.remindersEnabled
        case "contacts": model.contactsEnabled
        default: model.healthEnabled
        }
    }
    private var busy: Bool {
        let data = model.deviceData
        switch kind {
        case "calendar": return data.isRequestingCalendarAccess
        case "reminders": return data.isRequestingRemindersAccess
        case "contacts": return data.isRequestingContactsAccess
        default: return data.isRequestingHealthAccess
        }
    }
    private var permissionAvailable: Bool {
        switch kind {
        case "calendar": model.deviceData.canReadCalendar
        case "reminders": model.deviceData.canUseReminders
        case "contacts": model.deviceData.canReadContacts
        default: false
        }
    }
    private var status: String {
        if !enabled && permissionAvailable { return "Not enabled in Impo · permission available" }
        switch kind {
        case "calendar": return model.deviceData.calendarStatus
        case "reminders": return model.deviceData.remindersStatus
        case "contacts": return model.deviceData.contactsStatus
        default: return model.deviceData.healthStatus
        }
    }
    private var title: String {
        switch kind {
        case "calendar": "Apple Calendar"
        case "reminders": "Apple Reminders"
        case "contacts": "Apple Contacts"
        default: "Apple Health"
        }
    }
    private var symbol: String {
        switch kind {
        case "calendar": "calendar"
        case "reminders": "checklist"
        case "contacts": "person.crop.circle"
        default: "heart.fill"
        }
    }
    private var summary: String {
        switch kind {
        case "calendar": "Read events to help plan your day. Impo does not create or change events."
        case "reminders": "Read your reminders, and add one when you ask. Impo does not change or delete existing reminders."
        case "contacts": "Look up people you ask about. Impo does not change your contacts."
        default: "Read the Health data you choose to share: activity, heart and vitals, body measurements, sleep, workouts and nutrition. Your agent gets the full records it asks for, not a summary. Impo does not write to Health."
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            HStack(spacing: AppSpace.s3) {
                ImpoIcon(symbol, size: 20).foregroundStyle(InstantStyle.iconStrong)
                    .frame(width: 42, height: 42)
                    .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    Text(title).font(AppFont.h3)
                    if kind == "health" {
                        Text("HealthKit · Read-only")
                            .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            .accessibilityIdentifier("connection.health.integration")
                    }
                }
                Spacer()
                if busy { ProgressView().controlSize(.small).tint(InstantStyle.forest) }
            }
            if kind == "health" { healthDataTypes }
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
            if kind == "health" {
                Text("Apple keeps read permission private. No returned data can mean no records or no access. Apple shows its permission sheet only once per data type; afterwards change what Impo can read in the Health app under your profile → Apps → Impo.")
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .foregroundStyle(InstantStyle.ink)
        .padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading)
        .paperSurface()
    }

    private var healthDataTypes: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Rectangle().fill(InstantStyle.border).frame(height: 1)
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), alignment: .leading),
                                    count: dynamicTypeSize.isAccessibilitySize ? 1 : 2),
                      alignment: .leading, spacing: AppSpace.s3) {
                healthDataType("Activity", symbol: "footprints", identifier: "activity")
                healthDataType("Heart & vitals", symbol: "heart", identifier: "heart-vitals")
                healthDataType("Body", symbol: "chart-column", identifier: "body")
                healthDataType("Sleep & workouts", symbol: "moon", identifier: "sleep-workouts")
                healthDataType("Nutrition", symbol: "utensils", identifier: "nutrition")
            }
            .padding(.vertical, AppSpace.s1)
            Rectangle().fill(InstantStyle.border).frame(height: 1)
        }
    }

    private func healthDataType(_ title: String, symbol: String, identifier: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
            ImpoIcon(symbol, size: 18).foregroundStyle(InstantStyle.muted)
                .accessibilityHidden(true)
            Text(title).font(AppFont.ui.weight(.medium))
                .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("connection.health.data.\(identifier)")
    }

    /// After the user has answered HealthKit's sheet for every type, asking again shows nothing; send them to the Health app instead.
    private var healthReviewed: Bool { kind == "health" && enabled && !model.deviceData.healthReviewPending }

    @ViewBuilder private var accessActions: some View {
        Button(healthReviewed ? "Open Health app" : enabled ? "Review access" : "Connect") {
            if healthReviewed { openURL(URL(string: "x-apple-health://")!) }
            else { Task { await model.connectDeviceData(kind) } }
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
