import SwiftUI
import InstantClient

/// Settings → Shared links: the account's public links, newest first (contracts/shares.md, Shared links in Settings).
struct SharedLinksView: View {
    @Environment(AppModel.self) private var model
    @State private var shares: [Share] = []
    @State private var loading = true
    @State private var error: String?
    @State private var stopping: Set<String> = []

    var body: some View {
        SettingsPage(title: String(localized: "Shared links"), space: true) {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s4) {
                    Text("Anyone with one of these links can see what you shared. Stop sharing to turn a link off.")
                        .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    if loading && shares.isEmpty {
                        ProgressView("Loading shared links…")
                    } else if let error, shares.isEmpty {
                        Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.accent)
                        Button("Retry") { Task { await load() } }.buttonStyle(SecondaryButtonStyle())
                    } else if shares.isEmpty {
                        Text("Links you share appear here.").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                            .frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, AppSpace.s3)
                            .accessibilityIdentifier("shares.empty")
                    } else {
                        if let error { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.accent) }
                        VStack(spacing: 0) {
                            ForEach(shares) { share in
                                row(share)
                                if share.id != shares.last?.id { Rectangle().fill(InstantStyle.border).frame(height: AppLayout.hairline) }
                            }
                        }
                    }
                }.padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4)
            }.scrollIndicators(.hidden)
        }
        .task(id: model.listeningScope) { await load() }
    }

    private func row(_ share: Share) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text(share.title).font(AppFont.body).foregroundStyle(InstantStyle.ink).lineLimit(2)
            Text(Self.detail(share)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            HStack(spacing: AppSpace.s4) {
                Button { ShareLinkSheet.present(share) } label: { ImpoLabel(String(localized: "Share"), icon: "share") }
                    .accessibilityIdentifier("shares.share.\(share.id)")
                Button { if let url = URL(string: share.url) { UIApplication.shared.open(url) } } label: { ImpoLabel(String(localized: "Open"), icon: "arrow-up-right") }
                    .accessibilityIdentifier("shares.open.\(share.id)")
                Spacer(minLength: 0)
                Button(stopping.contains(share.id) ? String(localized: "Stopping…") : String(localized: "Stop sharing")) { stop(share) }
                    .disabled(stopping.contains(share.id))
                    .accessibilityIdentifier("shares.stop.\(share.id)")
            }.buttonStyle(TextButtonStyle()).font(AppFont.ui)
        }.padding(.vertical, AppSpace.s3).frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier("shares.row.\(share.id)")
    }

    /// "Reply · Nov 1, 2026".
    static func detail(_ share: Share) -> String {
        let kind = switch share.kind { case "rewind": String(localized: "Rewind"); case "post": FeatureNames.moments; default: String(localized: "Reply") }
        guard let date = ServerDate.parse(share.createdAt) else { return kind }
        return "\(kind) · \(date.formatted(date: .abbreviated, time: .omitted))"
    }

    @MainActor private func load() async {
        let scope = model.listeningScope
        guard let client = model.liveClient() else { loading = false; error = String(localized: "Sign in to see your shared links."); return }
        loading = true
        defer { if model.listeningScope == scope { loading = false } }
        do {
            let loaded = try await client.shares()
            guard !Task.isCancelled, model.listeningScope == scope else { return }
            shares = loaded; error = nil
        } catch {
            if !Task.isCancelled, model.listeningScope == scope { self.error = String(localized: "Couldn't load your shared links. Check your connection and try again.") }
        }
    }

    /// No confirmation: the link stops at once and its row leaves the list.
    private func stop(_ share: Share) {
        guard let client = model.liveClient() else { return }
        let scope = model.listeningScope
        stopping.insert(share.id); error = nil
        Task {
            defer { stopping.remove(share.id) }
            do {
                try await client.stopSharing(id: share.id)
                guard model.listeningScope == scope else { return }
                shares.removeAll { $0.id == share.id }
            } catch {
                guard model.listeningScope == scope else { return }
                self.error = String(localized: "Couldn't stop sharing. Try again.")
            }
        }
    }
}
