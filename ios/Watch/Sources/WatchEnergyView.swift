import SwiftUI

struct WatchEnergyView: View {
    @Environment(WatchSessionModel.self) private var session
    @State private var summary = ""
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Text(summary).font(.footnote)
                Text("Battery describes the whole watch. CPU describes Impo. Samples stay on this watch for up to 7 days (20 MB). No audio or transcript is included.")
                    .font(.caption).foregroundStyle(.secondary)
                Button("Refresh") { refresh() }
                Button("Send logs to iPhone") { session.sendEnergyLogs() }
                    .disabled(session.sendingEnergyLogs).accessibilityIdentifier("watch.energy.send")
                if let status = session.energyLogStatus { Text(status).font(.caption) }
            }
        }.containerBackground(for: .navigation) { WatchFrostedBackground() }.navigationTitle("Energy diagnostics").task { refresh() }
    }
    private func refresh() {
        RewindEnergyMonitor.shared.sample(reason: "debug_refresh")
        summary = RewindEnergyMonitor.shared.summary
    }
}
