import SwiftUI
import SafariServices
import InstantClient

/// External apps from the server's connector shelf: what is connected, a few suggestions,
/// and a searchable directory of everything else.
struct ConnectorsSection: View {
    @Environment(AppModel.self) private var model
    @State private var selected: ConnectorSummary?
    @State private var browsing = false

    var body: some View {
        let connectors = model.connectors
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            ImpoLabel("Apps", icon: "square.grid.2x2.fill").font(AppFont.h3).padding(.top, AppSpace.s3)
            if !connectors.isAvailable {
                Text(model.debugMode ? "Apps are unavailable in offline Demo. Enable your local server in Settings → Debug, then return to connect." : "Sign in to connect apps.")
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    .accessibilityIdentifier("connection.apps.offline")
            } else if !connectors.loaded {
                if connectors.isBusy {
                    HStack(spacing: AppSpace.s2) { ProgressView().controlSize(.small).tint(InstantStyle.forest); Text("Loading apps…").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
                } else {
                    Button("Try again") { connectors.reload() }
                        .font(AppFont.bodySmall.weight(.medium)).foregroundStyle(InstantStyle.forest).frame(minHeight: 44)
                        .accessibilityIdentifier("connection.apps.retry")
                }
            } else {
                Text("Connect an account and ask Impo to work in it for you.")
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                if !connectors.active.isEmpty {
                    ConnectorList(items: connectors.active) { selected = $0 }
                }
                if !connectors.suggested.isEmpty {
                    Text("Suggested").textCase(.uppercase).accessibilityLabel("Suggested").font(AppFont.eyebrow).foregroundStyle(InstantStyle.muted).padding(.top, AppSpace.s2)
                    ConnectorList(items: connectors.suggested) { selected = $0 }
                }
                Button { browsing = true } label: {
                    HStack {
                        Text("Browse all \(connectors.connectors.count) apps").font(AppFont.ui.weight(.medium))
                        Spacer()
                        ImpoIcon("magnifyingglass")
                    }.font(AppFont.button).foregroundStyle(InstantStyle.ink).padding(.horizontal, AppSpace.s5).frame(minHeight: 44)
                    .background(InstantStyle.secondary, in: Capsule()).contentShape(Capsule())
                }.buttonStyle(PressStyle()).accessibilityIdentifier("connection.apps.browse")
            }
            if let error = connectors.error, connectors.errorToolkit == nil {
                Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("connection.apps.error")
            }
        }
        .sheet(item: $selected) { ConnectorDetailSheet(toolkit: $0.toolkit) }
        .sheet(isPresented: $browsing) { ConnectorDirectorySheet() }
    }
}

private struct ConnectorList: View {
    let items: [ConnectorSummary]
    let open: (ConnectorSummary) -> Void
    var body: some View {
        VStack(spacing: 0) {
            ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                if index > 0 { Divider().overlay(InstantStyle.border.opacity(0.6)).padding(.leading, 60) }
                ConnectorRow(connector: item) { open(item) }
            }
        }.paperSurface()
    }
}

private struct ConnectorRow: View {
    @Environment(AppModel.self) private var model
    let connector: ConnectorSummary
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            HStack(spacing: AppSpace.s3) {
                ConnectorLogo(connector: connector, size: 34)
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    Text(connector.name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                    if connector.status != .disconnected || model.connectors.awaitingToolkit == connector.toolkit {
                        Text(model.connectors.statusText(connector.toolkit)).font(AppFont.meta).foregroundStyle(connector.status == .connected ? InstantStyle.forest : InstantStyle.muted)
                    } else if let description = connector.description {
                        Text(description).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1)
                    }
                }
                Spacer(minLength: 8)
                if model.connectors.busyToolkit == connector.toolkit { ProgressView().controlSize(.small).tint(InstantStyle.forest) }
                else if connector.status == .connected { ImpoIcon("checkmark.circle.fill").foregroundStyle(InstantStyle.forest) }
                ImpoIcon("chevron.right", size: 14).foregroundStyle(InstantStyle.icon)
            }.padding(.horizontal, AppSpace.s4).frame(minHeight: 60).contentShape(Rectangle())
        }.buttonStyle(RowPressStyle()).accessibilityIdentifier("connector.\(connector.toolkit)")
    }
}

struct ConnectorLogo: View {
    let connector: ConnectorSummary
    let size: CGFloat
    var body: some View {
        let url = connector.logoURL.flatMap(URL.init(string:)).flatMap { $0.scheme == "https" ? $0 : nil }
        AsyncImage(url: url) { phase in
            if let image = phase.image { image.resizable().scaledToFit().padding(size * 0.14) }
            else { Text(connector.name.prefix(1).uppercased()).font(.system(size: size * 0.45, weight: .semibold)).foregroundStyle(InstantStyle.forest) }
        }
        .frame(width: size, height: size)
        .background(InstantStyle.paperElevated, in: RoundedRectangle(cornerRadius: size * 0.3, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: size * 0.3, style: .continuous).strokeBorder(InstantStyle.border, lineWidth: 1))
        .accessibilityHidden(true)
    }
}

private struct ConnectorDirectorySheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    @State private var selected: ConnectorSummary?
    var body: some View {
        let results = model.connectors.search(query)
        ZStack {
            InstantBackground()
            VStack(spacing: AppSpace.s3) {
                HStack {
                    Text("All apps").font(AppFont.h1)
                    Spacer()
                    Button("Done") { dismiss() }.font(AppFont.ui.weight(.medium)).foregroundStyle(InstantStyle.ink)
                        .padding(.horizontal, AppSpace.s4).frame(minHeight: 44).instantGlass(cornerRadius: 22)
                }.padding(.horizontal, AppLayout.pageInset)
                HStack(spacing: AppSpace.s2) {
                    ImpoIcon("magnifyingglass").foregroundStyle(InstantStyle.muted)
                    TextField("Search apps", text: $query).textInputAutocapitalization(.never).autocorrectionDisabled()
                        .accessibilityIdentifier("connection.apps.search")
                }.padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface().padding(.horizontal, AppLayout.pageInset)
                ScrollView {
                    if results.isEmpty {
                        Text("No apps match “\(query)”.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.top, AppSpace.s6)
                    } else {
                        ConnectorList(items: results) { selected = $0 }.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s1).padding(.bottom, AppSpace.s8)
                    }
                }.scrollIndicators(.hidden).scrollDismissesKeyboard(.interactively)
            }.padding(.top, AppSpace.s4)
        }
        .foregroundStyle(InstantStyle.ink).presentationDragIndicator(.visible)
        .sheet(item: $selected) { ConnectorDetailSheet(toolkit: $0.toolkit) }
    }
}

struct ConnectorDetailSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let toolkit: String

    var body: some View {
        @Bindable var connectors = model.connectors
        let connector = connectors.connector(toolkit)
        let name = connector?.name ?? toolkit
        let status = connector?.status
        let busy = connectors.busyToolkit == toolkit
        ZStack {
            InstantBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    HStack(spacing: AppSpace.s3) {
                        if let connector { ConnectorLogo(connector: connector, size: 46) }
                        Text(name).font(AppFont.h1)
                        Spacer()
                        if busy { ProgressView().controlSize(.small).tint(InstantStyle.forest) }
                        CircleButton(symbol: "xmark", label: "Close") { dismiss() }
                    }
                    if let description = connector?.description {
                        Text(description).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    }
                    StatusLine(text: connectors.statusText(toolkit), tone: status == .connected ? .normal : .muted)
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("connection.\(toolkit).status")
                    if connectors.isAvailable {
                        HStack(spacing: AppSpace.s4) {
                            if status != .connected {
                                Button(status == .expired ? "Reconnect" : "Connect") { connectors.connect(toolkit) }
                                    .buttonStyle(PrimaryButtonStyle()).fixedSize()
                                    .accessibilityIdentifier("connection.\(toolkit)")
                            }
                            Button("Refresh") { connectors.refreshStatus(toolkit, checkAuthorization: true) }
                                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).frame(minHeight: 44)
                                .accessibilityIdentifier("connection.\(toolkit).refresh")
                            if status == .connected || status == .pending || connectors.awaitingToolkit == toolkit {
                                Button("Disconnect") { connectors.disconnect(toolkit) }
                                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).frame(minHeight: 44)
                                    .accessibilityIdentifier("connection.\(toolkit).disconnect")
                            }
                        }.buttonStyle(.plain).disabled(connectors.isBusy)
                        Text("Authorize in the secure browser, then return here. Your account is connected only after the server verifies it. Impo uses \(name) only when you ask. Relevant content is sent to Impo and its AI service when you ask.")
                            .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                    if let error = connectors.error, connectors.errorToolkit == toolkit {
                        Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            .accessibilityIdentifier("connection.\(toolkit).error")
                    }
                }
                .padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading)
                .paperSurface().padding(AppSpace.s4)
            }.scrollIndicators(.hidden)
        }
        .foregroundStyle(InstantStyle.ink).presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
        .sheet(item: $connectors.authorization, onDismiss: { connectors.refreshStatus(toolkit, checkAuthorization: true) }) { authorization in
            ConnectorAuthorizationSheet(url: authorization.url).ignoresSafeArea().swipeToDismiss()
        }
    }
}

private struct ConnectorAuthorizationSheet: UIViewControllerRepresentable {
    @Environment(\.dismiss) private var dismiss
    let url: URL

    func makeCoordinator() -> Coordinator { Coordinator(onDismiss: { dismiss() }) }
    func makeUIViewController(context: Context) -> SFSafariViewController {
        let controller = SFSafariViewController(url: url)
        controller.delegate = context.coordinator
        controller.dismissButtonStyle = .done
        controller.preferredBarTintColor = UIColor(InstantStyle.paperElevated)
        controller.preferredControlTintColor = UIColor(InstantStyle.forest)
        return controller
    }
    func updateUIViewController(_ controller: SFSafariViewController, context: Context) {}

    final class Coordinator: NSObject, SFSafariViewControllerDelegate {
        let onDismiss: () -> Void
        init(onDismiss: @escaping () -> Void) { self.onDismiss = onDismiss }
        func safariViewControllerDidFinish(_ controller: SFSafariViewController) { onDismiss() }
    }
}
