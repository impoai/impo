import SwiftUI
import InstantClient

extension EchoLocationSpan {
    var placeLabel: String { [district, city].compactMap { $0 }.joined(separator: ", ") }
    var timeLabel: String {
        let formatter = ISO8601DateFormatter(); formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        guard let start = formatter.date(from: from) ?? ISO8601DateFormatter().date(from: from),
              let end = formatter.date(from: to) ?? ISO8601DateFormatter().date(from: to) else { return "Rewind time" }
        let first = start.formatted(date: .omitted, time: .shortened), last = end.formatted(date: .omitted, time: .shortened)
        return first == last ? first : "\(first) – \(last)"
    }
}

extension EchoLocationContext {
    /// nil when there is nothing to say: missing location is simply not shown.
    var displayLabel: String? {
        if let label, !label.isEmpty { return label }
        let places = Set(spans.map { $0.placeLabel + ", " + $0.country })
        if places.count > 1 { return "Multiple locations" }
        return spans.first.map { "Near \($0.placeLabel)" }
    }
    /// One entry per stay: consecutive samples of the same area merge even across pauses in speech.
    var displaySpans: [EchoLocationSpan] {
        var result: [EchoLocationSpan] = []
        for span in spans {
            if let last = result.last, last.placeLabel == span.placeLabel, last.country == span.country {
                result[result.count - 1] = EchoLocationSpan(from: last.from, to: span.to, capturedAt: last.capturedAt,
                    accuracyMeters: max(last.accuracyMeters, span.accuracyMeters), granularity: span.granularity,
                    city: span.city, country: span.country, district: span.district)
            } else { result.append(span) }
        }
        return result
    }
}

struct EchoLocationSettings: View {
    @Environment(ListeningModel.self) private var listening
    @Environment(\.openURL) private var openURL
    var body: some View {
        @Bindable var listening = listening
        Toggle(isOn: $listening.locationEnabled) { Text("Add location to Rewind").font(AppFont.body) }
            .tint(InstantStyle.forest).frame(minHeight: 44)
            .accessibilityIdentifier("echo.location.enabled")
        Text("Adds the city or area of each Rewind, including while your iPhone is locked. Stops when the Rewind stops. Coordinates are not sent to Impo.")
            .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
        if listening.locationEnabled, !listening.locationStatus.isEmpty {
            Text(listening.locationStatus).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                .accessibilityIdentifier("echo.location.status")
            Button {
                if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
            } label: { ListRowLabel(icon: "map-pin", title: "Location permission settings", detail: nil, trailing: "arrow.up.right") }
                .buttonStyle(RowPressStyle()).padding(.horizontal, -AppSpace.s3)
        }
    }
}

struct EchoLocationDetail: View {
    let location: EchoLocationContext?
    let edit: () -> Void
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            HStack(alignment: .firstTextBaseline) {
                if let text = location?.displayLabel {
                    ImpoLabel(text, icon: "mappin.and.ellipse").font(AppFont.rowTitle)
                        .accessibilityIdentifier("echo.detail.location")
                }
                Spacer(minLength: 12)
                Button(location?.label == nil ? (location?.displayLabel == nil ? "Add location" : "Add label") : "Edit label", action: edit)
                    .font(AppFont.ui.weight(.medium)).foregroundStyle(InstantStyle.ink)
                    .padding(.horizontal, AppSpace.s3).frame(minHeight: 44).background(InstantStyle.secondary, in: Capsule())
                    .accessibilityIdentifier("echo.location.edit")
            }
            if location?.label != nil { Text("Your label".uppercased()).font(AppFont.eyebrow).foregroundStyle(InstantStyle.muted).accessibilityLabel("Your label") }
            // A single place is already the heading; list stays only when there is more to tell.
            if let spans = location?.displaySpans, spans.count > 1 || (location?.label != nil && !spans.isEmpty) {
                ForEach(Array(spans.enumerated()), id: \.offset) { _, span in
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        Text("Near \(span.placeLabel), \(span.country)")
                        Text(span.timeLabel).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                }
            }
        }.font(AppFont.ui)
    }
}

struct EchoLocationLabelEditor: View {
    let segment: ListeningSegment
    let saved: (ListeningSegment) -> Void
    @Environment(ListeningModel.self) private var listening
    @Environment(\.dismiss) private var dismiss
    @State private var label: String
    @State private var saving = false
    @State private var error: String?
    init(segment: ListeningSegment, saved: @escaping (ListeningSegment) -> Void) {
        self.segment = segment; self.saved = saved
        _label = State(initialValue: segment.location?.label ?? "")
    }
    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    Text("Your location label").font(AppFont.body).foregroundStyle(InstantStyle.ink)
                    TextField("Home, Office, or another place", text: $label)
                        .font(AppFont.body).padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface()
                        .accessibilityIdentifier("echo.location.label")
                    HStack(spacing: AppSpace.s2) {
                        ForEach(["Home", "Office"], id: \.self) { suggestion in
                            Button(suggestion) { label = suggestion }.buttonStyle(ChoiceChipStyle(selected: label == suggestion))
                        }
                    }
                    Text("This is your annotation. Device location and transcript text stay unchanged. Leave blank to remove the label.")
                        .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    if let error { Text(error).font(AppFont.ui).foregroundStyle(InstantStyle.destructive) }
                }.padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s5)
            }.background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
                .navigationTitle("Location label").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(saving) }
                    ToolbarItem(placement: .confirmationAction) {
                        Button(saving ? "Saving…" : "Save") {
                            saving = true; error = nil
                            Task {
                                defer { saving = false }
                                do {
                                    let value = label.trimmingCharacters(in: .whitespacesAndNewlines)
                                    let updated = try await listening.labelLocation(segment, label: value.isEmpty ? nil : value)
                                    saved(updated); dismiss()
                                } catch is CancellationError { dismiss() }
                                catch { self.error = "Couldn't save this label. Please try again." }
                            }
                        }.disabled(saving || label.utf16.count > 80 || label.rangeOfCharacter(from: .controlCharacters) != nil)
                            .accessibilityIdentifier("echo.location.save")
                    }
                }
        }.tint(InstantStyle.forest).interactiveDismissDisabled(saving)
    }
}
