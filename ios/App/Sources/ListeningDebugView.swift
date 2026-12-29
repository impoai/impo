import SwiftUI

struct ListeningDebugView: View {
    @Environment(ListeningModel.self) private var listening
    @Environment(\.dismiss) private var dismiss
    @State private var logs = String(localized: "Loading…")
    @State private var filter = ""
    @State private var exportURL: URL?
    @State private var error: String?
    @State private var energySummary = ""
    private var visible: [String] {
        logs.split(separator:"\n").filter { filter.isEmpty || $0.localizedCaseInsensitiveContains(filter) }.reversed().map(String.init)
    }
    var body: some View {
        NavigationStack {
            ScrollView {
                // One lazy row per event: 500 lines joined into one Text are laid out all at once.
                LazyVStack(alignment:.leading,spacing:18) {
                    Text(listening.diagnosticSummary).font(AppFont.ui.monospaced()).textSelection(.enabled)
                        .accessibilityIdentifier("listening.debug-status")
                    Text(energySummary).font(AppFont.ui.monospaced()).textSelection(.enabled)
                        .accessibilityIdentifier("listening.debug-energy")
                    Text("Energy is sampled once a minute while Impo runs. Battery drop describes the whole device; CPU describes this app. A battery rate needs 5 minutes unplugged without a Rewind or foreground change. Thermal state is a system status, not a temperature reading.")
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    Text("Logs stay on this iPhone for up to 7 days (20 MB). Audio, transcripts and sign-in tokens are excluded. On Apple Watch, open Energy diagnostics and tap Send logs to iPhone. Then prepare a new export here to include both devices.")
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    HStack {
                        Button("Refresh") { Task { await refresh() } }
                        Spacer()
                        Button("Prepare export") { Task {
                            do { exportURL = try await ListeningDiagnostics.shared.export(); error = nil }
                            catch { self.error = String(localized: "Couldn't export logs. Please try again.") }
                        } }.accessibilityIdentifier("listening.debug-export")
                    }
                    if let exportURL { ShareLink(String(localized: "Share logs"),item:exportURL).accessibilityIdentifier("listening.debug-share") }
                    if let error { Text(error).font(AppFont.bodySmall) }
                    TextField("Filter by energy.sample, event or batch ID",text:$filter).textInputAutocapitalization(.never).autocorrectionDisabled()
                        .padding(12).paperSurface(cornerRadius:12)
                    Text("Latest 500 events · newest first").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    let lines = visible
                    if lines.isEmpty { Text("No matching events.").font(AppFont.label.weight(.regular).monospaced()).accessibilityIdentifier("listening.debug-logs") }
                    ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                        Text(line).font(AppFont.label.weight(.regular).monospaced())
                            .textSelection(.enabled).frame(maxWidth:.infinity,alignment:.leading).accessibilityIdentifier("listening.debug-logs")
                    }
                }.padding(20)
            }.background(InstantStyle.paper).navigationTitle("Energy diagnostics").navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement:.topBarTrailing) { Button("Done") { dismiss() } } }
                .task { await refresh() }
        }.tint(InstantStyle.forest)
    }
    private func refresh() async {
        listening.diagnosticHeartbeat()
        RewindEnergyMonitor.shared.sample(reason: "debug_refresh")
        energySummary = RewindEnergyMonitor.shared.summary
        do { logs = try await ListeningDiagnostics.shared.read(); error = nil }
        catch { self.error = String(localized: "Couldn't read diagnostic logs.") }
    }
}
