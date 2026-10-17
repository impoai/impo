import SwiftUI
import InstantClient


struct TodaySettingsView: View {
    @Environment(TodayModel.self) private var today
    @Environment(\.dismiss) private var dismiss
    @State private var slots: [TodaySlot] = []
    @State private var content = TodayContentPreferences()
    @State private var busy = false
    @State private var error: String?
    @Environment(ClientPermissions.self) private var permissions
    @Environment(\.openURL) private var openURL
    @State private var showManualCity = false
    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach([("suggestion", "Next steps"), ("connect", "Connection suggestions"), ("recap", "Earlier brief updates")], id: \.0) { key, label in
                        Toggle(label, isOn: Binding(get: { content.categories[key] ?? true }, set: { content.categories[key] = $0 }))
                            .accessibilityIdentifier("today.category.\(key)")
                    }
                    Button("Restore hidden suggestions") {
                        Task { busy = true; defer { busy = false }; do { try await today.resetSuggestions() } catch { self.error = error.localizedDescription } }
                    }.disabled(busy || !today.isLive)
                } header: { SectionEyebrow(text: "What appears in Today") } footer: { TodayFormFooter("Show or hide historical summaries with Earlier brief updates. Rewind-ready posts remain in Today. Manage push alerts in Notifications.") }.listRowBackground(InstantStyle.paperElevated)
                Section {
                    ForEach($slots) { $slot in
                        VStack(alignment: .leading, spacing: AppSpace.s2) {
                            Toggle(slot.label, isOn: $slot.enabled)
                            if slot.enabled {
                                Picker("After", selection: $slot.hour) {
                                    ForEach(0..<24, id: \.self) { hour in Text(String(format: "%02d:00", hour)).tag(hour) }
                                }
                            }
                        }
                    }
                } header: { SectionEyebrow(text: "Morning Brief") } footer: { TodayFormFooter("Once each day, on the first check within three hours of this time. Checks run about an hour apart.") }.listRowBackground(InstantStyle.paperElevated)
                Section {
                    LabeledContent("Time zone", value: today.settings?.timeZone ?? TimeZone.current.identifier)
                    LabeledContent("Language", value: Locale.current.localizedString(forIdentifier: today.settings?.locale ?? Locale.current.identifier) ?? Locale.current.identifier)
                    Text("Language and time zone follow your iPhone settings.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    if let location = today.settings?.location {
                        LabeledContent(location.source == .manual ? "Chosen city" : "Current city", value: location.city)
                            .accessibilityElement(children: .combine).accessibilityIdentifier("today.city")
                        Text(location.source == .manual ? "Chosen by you. Kept until you change it." : "Updates automatically while you use Impo.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                    if permissions.cityPermission == .authorized {
                        Button("Refresh current city") { Task { await permissions.activate(context: today, forceCity: true, offerCityFallback: false); if permissions.canChooseCity { showManualCity = true } } }
                            .disabled(permissions.updatingCity || !today.isLive).accessibilityIdentifier("today.use-city")
                    } else if permissions.cityPermission == .notDetermined {
                        Button("Enable automatic location") { Task { await permissions.activate(context: today, forceCity: true, offerCityFallback: false); if permissions.canChooseCity { showManualCity = true } } }
                            .disabled(permissions.updatingCity || !today.isLive).accessibilityIdentifier("today.use-city")
                    } else if permissions.cityPermission == .denied {
                        Button("Enable location in Settings") { if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) } }
                    } else { Text("Location is restricted on this iPhone.").font(AppFont.meta) }
                    if permissions.canChooseCity {
                        Button(today.settings?.location?.source == .manual ? "Change chosen city" : "Choose a city") { showManualCity = true }
                            .disabled(!today.isLive).accessibilityIdentifier("today.choose-city")
                    }
                    if let error = permissions.cityError { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                    if permissions.updatingCity { ProgressView("Updating your city…") }
                    if today.settings?.location?.source == .manual {
                        Button("Remove chosen city", role: .destructive) {
                            Task { busy = true; do { try await today.save(clearLocation: true) } catch { self.error = error.localizedDescription }; busy = false }
                        }.disabled(busy)
                    }
                } header: { SectionEyebrow(text: "Your context") } footer: { TodayFormFooter("Morning Brief follows your time zone. Rewind can attach nearby places while it is on, including with the screen locked. Coordinates stay on your iPhone.") }.listRowBackground(InstantStyle.paperElevated)
                if busy { ProgressView() }
                if let error { Text(error).foregroundStyle(.red) }
            }.scrollContentBackground(.hidden).background(InstantStyle.paper).tint(InstantStyle.forest)
                .foregroundStyle(InstantStyle.ink)
                .navigationTitle("Today preferences").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Save") { Task { busy = true; do { try await today.save(slots: slots, contentPreferences: content); dismiss() } catch { self.error = error.localizedDescription; busy = false } } }
                            .disabled(busy || slots.isEmpty || !today.isLive).accessibilityIdentifier("today.settings-save")
                    }
                }
        }.onAppear { slots = (today.settings?.slots ?? []).filter { $0.id == "morning" }; if slots.isEmpty { slots = [TodaySlot(id: "morning", label: "Morning Brief", hour: 8, enabled: false)] }; content = today.settings?.contentPreferences ?? TodayContentPreferences() }
            .task { await permissions.refreshStatus() }
            .sheet(isPresented: $showManualCity) { ManualCityView().swipeToDismiss() }
    }
}

private struct TodayFormFooter: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View { Text(text).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
}
