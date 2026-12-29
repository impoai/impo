import SwiftUI

struct RewindPlayerBar: View {
    let player: RewindAudioPlayer
    let zone: TimeZone?
    @State private var scrub: Double?

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if player.phase == .failed {
                HStack(spacing: AppSpace.s3) {
                    Text("Couldn't load the audio.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.attention)
                        .fixedSize(horizontal: false, vertical: true).frame(maxWidth: .infinity, alignment: .leading)
                    Button("Try again") { player.retry() }.buttonStyle(TextButtonStyle(fills: false)).accessibilityIdentifier("rewind.player.retry")
                }
            } else {
                RewindPlayerScrubber(player: player, zone: zone, scrub: $scrub)
                HStack(spacing: AppSpace.s1) {
                    RewindPlayerClock(player: player, zone: zone, scrub: scrub).frame(maxWidth: .infinity, alignment: .leading)
                    RewindPlayerTransport(player: player)
                    RewindPlayerOptions(player: player).frame(maxWidth: .infinity, alignment: .trailing)
                }
            }
            if let notice = player.notice {
                Text(notice).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    .padding(.top, AppSpace.s1).accessibilityIdentifier("rewind.player.notice")
            }
        }
        .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s1).padding(.bottom, AppSpace.s2)
        .frame(maxWidth: 680).frame(maxWidth: .infinity)
        .background(alignment: .top) { Rectangle().fill(InstantStyle.border).frame(height: 1).accessibilityHidden(true) }
        .background(InstantStyle.paperElevated)
        .tint(InstantStyle.forest)
        .accessibilityElement(children: .contain).accessibilityLabel("Rewind audio").accessibilityIdentifier("rewind.player")
    }
}

enum RewindPlayerText {
    static func clock(_ date: Date, zone: TimeZone?) -> String {
        CachedFormatter.date("time-medium", zone: zone) { $0.dateStyle = .none; $0.timeStyle = .medium }.string(from: date)
    }

    static func offset(_ value: TimeInterval) -> String {
        let seconds = value.isFinite ? max(0, Int(value)) : 0
        let hours = seconds / 3600, minutes = seconds / 60 % 60
        let tail = String(format: "%02d", seconds % 60)
        return hours > 0 ? "\(hours):\(String(format: "%02d", minutes)):\(tail)" : "\(minutes):\(tail)"
    }

    static func rate(_ value: Float) -> String {
        (value == value.rounded() ? String(Int(value)) : String(format: "%.1f", value)) + "×"
    }
}

private struct RewindPlayerScrubber: View {
    let player: RewindAudioPlayer
    let zone: TimeZone?
    @Binding var scrub: Double?

    var body: some View {
        let total = max(player.timeline.duration, 1)
        let value = min(scrub ?? player.elapsed, total)
        Slider(value: Binding(get: { value }, set: { scrub = $0 }), in: 0...total) { editing in
            guard !editing, let target = scrub else { return }
            scrub = nil
            player.seek(elapsed: target)
        }
        .disabled(!player.canSeek)
        .padding(.horizontal, AppSpace.s2)
        .accessibilityLabel("Position in the audio")
        .accessibilityValue(player.timeline.date(elapsed: value).map { RewindPlayerText.clock($0, zone: zone) } ?? RewindPlayerText.offset(value))
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: player.skip(by: RewindAudioPlayer.skip)
            case .decrement: player.skip(by: -RewindAudioPlayer.skip)
            @unknown default: break
            }
        }
        .accessibilityIdentifier("rewind.player.scrubber")
    }
}

private struct RewindPlayerClock: View {
    let player: RewindAudioPlayer
    let zone: TimeZone?
    let scrub: Double?

    var body: some View {
        let value = (scrub ?? player.elapsed).rounded(.down)
        VStack(alignment: .leading, spacing: 0) {
            Text(player.timeline.date(elapsed: value).map { RewindPlayerText.clock($0, zone: zone) } ?? "–")
                .font(AppFont.ui.weight(.medium)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.8)
                .accessibilityLabel("Time of this moment").accessibilityIdentifier("rewind.player.clock")
            Text(player.phase == .loading || player.phase == .idle ? String(localized: "Loading audio…") : "\(RewindPlayerText.offset(value)) / \(RewindPlayerText.offset(player.timeline.duration))")
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).monospacedDigit().lineLimit(1).minimumScaleFactor(0.8)
        }
    }
}

private struct RewindPlayerTransport: View {
    let player: RewindAudioPlayer

    var body: some View {
        let ready = player.phase == .ready
        HStack(spacing: AppSpace.s1) {
            Button { player.skip(by: -RewindAudioPlayer.skip) } label: {
                ImpoIcon("fast-forward", size: 20).scaleEffect(x: -1, y: 1).frame(width: 44, height: 44)
            }.buttonStyle(ToolbarButtonStyle()).accessibilityLabel("Back 15 seconds").accessibilityIdentifier("rewind.player.back")
            Button { player.toggle() } label: {
                ZStack {
                    if player.waiting { ProgressView().controlSize(.small).tint(InstantStyle.onForest) }
                    else { ImpoIcon(player.playing ? "pause" : "play", size: 20) }
                }
                .frame(width: 48, height: 48).foregroundStyle(InstantStyle.onForest)
                .background(InstantStyle.forest, in: Circle()).opacity(ready ? 1 : 0.45)
            }.buttonStyle(PressStyle()).accessibilityLabel(player.playing ? String(localized: "Pause") : String(localized: "Play")).accessibilityIdentifier("rewind.player.toggle")
            Button { player.skip(by: RewindAudioPlayer.skip) } label: {
                ImpoIcon("fast-forward", size: 20).frame(width: 44, height: 44)
            }.buttonStyle(ToolbarButtonStyle()).accessibilityLabel("Forward 15 seconds").accessibilityIdentifier("rewind.player.forward")
        }
        .disabled(!ready)
    }
}

private struct RewindPlayerOptions: View {
    let player: RewindAudioPlayer

    var body: some View {
        HStack(spacing: 0) {
            if !player.following, player.paragraphID != nil {
                CircleButton(symbol: "locate-fixed", label: String(localized: "Follow playback"), glass: false) { player.follow() }
                    .accessibilityIdentifier("rewind.player.follow")
            }
            Button { player.nextRate() } label: {
                Text(RewindPlayerText.rate(player.rate)).font(AppFont.ui.weight(.medium)).monospacedDigit().frame(minWidth: 44, minHeight: 44)
            }.buttonStyle(ToolbarButtonStyle()).accessibilityLabel("Playback speed \(String(describing: RewindPlayerText.rate(player.rate)))")
                .accessibilityIdentifier("rewind.player.rate")
        }
    }
}
