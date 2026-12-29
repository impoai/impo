import SwiftUI
import CryptoKit
import SafariServices
import InstantClient

/// External apps from the server's connector shelf: what is connected, a few suggestions,
/// and a searchable directory of everything else.
struct ConnectorsSection: View {
    @Environment(AppModel.self) private var model
    @State private var selected: ConnectorSummary?
    @State private var browsing = false
    @State private var addingCustom = false

    var body: some View {
        let connectors = model.connectors
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            ImpoLabel(String(localized: "Apps"), icon: "square.grid.2x2.fill").font(AppFont.h3).padding(.top, AppSpace.s3)
            if !connectors.isAvailable {
                Text(model.debugMode ? String(localized: "Apps are unavailable in offline Demo. Enable your local server in Settings → About Impo → Debug, then return to connect.") : String(localized: "Sign in to connect apps."))
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    .accessibilityIdentifier("connection.apps.offline")
            } else if !connectors.loaded {
                if connectors.isRefreshingShelf {
                    HStack(spacing: AppSpace.s2) { ProgressView().controlSize(.small).tint(InstantStyle.forest); Text("Loading apps…").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
                } else {
                    Button("Try again") { connectors.reload() }
                        .font(AppFont.bodySmall.weight(.medium)).foregroundStyle(InstantStyle.forest).frame(minHeight: 44)
                        .accessibilityIdentifier("connection.apps.retry")
                }
            } else {
                Text("Connect an account and ask Impo to work in it for you.")
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                if connectors.catalogUnavailable { Text("The app catalog is temporarily unavailable. Your custom connections are still available.").font(AppFont.meta) }
                if connectors.customAvailable {
                    Button("Add custom connector") { addingCustom = true }
                        .buttonStyle(PrimaryButtonStyle()).frame(minHeight: 44)
                }
                if !connectors.active.isEmpty {
                    ConnectorRows(items: connectors.active) { selected = $0 }
                }
                if !connectors.suggested.isEmpty {
                    Text("Suggested").textCase(.uppercase).accessibilityLabel("Suggested").font(AppFont.eyebrow).foregroundStyle(InstantStyle.muted).padding(.top, AppSpace.s2)
                    ConnectorRows(items: connectors.suggested) { selected = $0 }
                }
                Button { browsing = true } label: {
                    HStack {
                        Text("Browse all \(String(describing: connectors.connectors.count)) apps").font(AppFont.ui.weight(.medium))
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
        .sheet(isPresented: $addingCustom) { CustomConnectorSheet() }
    }
}

private struct ConnectorRows: View {
    let items: [ConnectorSummary]
    let open: (ConnectorSummary) -> Void
    var body: some View {
        // Lazy: All apps lists hundreds of connectors, each with a logo.
        LazyVStack(spacing: 0) {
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
                    if let author = connector.author {
                        Text("Connected by \(author.name)").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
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
    let toolkit: String
    let name: String
    let logoURL: String?
    let size: CGFloat
    @State private var loaded: (url: URL, image: UIImage)?

    init(connector: ConnectorSummary, size: CGFloat) {
        self.init(toolkit: connector.toolkit, name: connector.name, logoURL: connector.logoURL, size: size)
    }

    init(toolkit: String, name: String, logoURL: String? = nil, size: CGFloat) {
        self.toolkit = toolkit; self.name = name; self.logoURL = logoURL; self.size = size
    }

    var body: some View {
        let url = logoURL.flatMap(URL.init(string:)).flatMap { $0.scheme == "https" && $0.host != nil ? $0 : nil }
        let image = loaded?.url == url ? loaded?.image : nil
        Group {
            if let image { Image(uiImage: image).resizable().renderingMode(.original).scaledToFit().padding(size * 0.14) }
            else { Text(name.prefix(1).uppercased()).font(.system(size: size * 0.45, weight: .semibold)).foregroundStyle(.white) }
        }
        .task(id: url) {
            guard let url, let image = await ConnectorLogoCache.shared.load(url), !Task.isCancelled else { return }
            loaded = (url, image)
        }
        .frame(width: size, height: size)
        .background(image == nil ? Self.fallback(toolkit) : .white, in: RoundedRectangle(cornerRadius: size * 0.3, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: size * 0.3, style: .continuous).strokeBorder(InstantStyle.border, lineWidth: 1))
        .accessibilityHidden(true)
    }

    static func paletteIndex(_ toolkit: String) -> Int {
        Int(toolkit.lowercased().utf8.reduce(UInt32(2_166_136_261)) { ($0 ^ UInt32($1)) &* 16_777_619 } % 8)
    }

    private static func fallback(_ toolkit: String) -> Color {
        let palette: [UInt32] = [0x365E47, 0x355783, 0x694B82, 0x8A4C51, 0x7B522A, 0x326366, 0x664D43, 0x4E586C]
        let hex = palette[paletteIndex(toolkit)]
        return Color(red: Double((hex >> 16) & 255) / 255, green: Double((hex >> 8) & 255) / 255, blue: Double(hex & 255) / 255)
    }
}

@MainActor private final class ConnectorLogoCache {
    static let shared = ConnectorLogoCache()
    private let pixels = 144
    private let memory = NSCache<NSURL, UIImage>()
    private let directory = URL.cachesDirectory.appending(path: "ConnectorLogos", directoryHint: .isDirectory)
    private var loading: [URL: Task<UIImage?, Never>] = [:]
    private var failed: [URL: Date] = [:]
    private var snapshot: Task<UIImage?, Never>?
    private var nextTrim = Date.distantPast

    private init() {
        memory.countLimit = 320
        memory.totalCostLimit = 24_000_000
    }

    func load(_ url: URL) async -> UIImage? {
        if let image = memory.object(forKey: url as NSURL) { return image }
        if let task = loading[url] { return await task.value }
        if let retry = failed[url], retry > Date() { return nil }
        let task = Task { await read(url) }
        loading[url] = task
        let image = await task.value
        loading[url] = nil
        if let image {
            let cost = (image.cgImage?.bytesPerRow ?? 0) * (image.cgImage?.height ?? 0)
            memory.setObject(image, forKey: url as NSURL, cost: cost)
            failed[url] = nil
        } else {
            failed[url] = Date().addingTimeInterval(60)
        }
        return image
    }

    private func read(_ url: URL) async -> UIImage? {
        let key = SHA256.hash(data: Data(url.absoluteString.utf8)).map { String(format: "%02x", $0) }.joined()
        let target = directory.appendingPathComponent(key + ".png")
        if let data = await Task.detached(priority: .utility, operation: { try? Data(contentsOf: target) }).value,
           let image = try? await DeliveredImageDecoder.load(data, maximumPixels: pixels) {
            Task.detached(priority: .utility) { DeliveredFileCache.markUsed(target) }
            return image
        }
        guard let (data, response) = try? await URLSession.shared.impoData(from: url, template: "/connector-images/{id}"),
              let status = (response as? HTTPURLResponse)?.statusCode, (200..<300).contains(status),
              data.count <= 2_000_000 else { return nil }
        let image: UIImage?
        if let bitmap = try? await DeliveredImageDecoder.load(data, maximumPixels: pixels) {
            image = bitmap
        } else if let svg = await Task.detached(priority: .utility, operation: { SVGSnapshot.document(data) }).value {
            image = await draw(svg)
        } else { return nil }
        guard let image else { return nil }
        let directory = directory
        let trim = Date() >= nextTrim
        if trim { nextTrim = Date().addingTimeInterval(3_600) }
        Task.detached(priority: .utility) {
            guard let png = image.pngData() else { return }
            try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try? png.write(to: target, options: .atomic)
            if trim { DeliveredFileCache.trim(to: 32_000_000, root: directory) }
        }
        return image
    }

    private func draw(_ svg: (data: Data, size: CGSize)) async -> UIImage? {
        let previous = snapshot
        let size = pixels
        let task = Task {
            _ = await previous?.value
            return try? await SVGSnapshot.render(svg, maximumPixels: size)
        }
        snapshot = task
        return await task.value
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
                        ConnectorRows(items: results) { selected = $0 }.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s1).padding(.bottom, AppSpace.s8)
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
    @State private var confirmingDisconnect = false
    let toolkit: String

    var body: some View {
        if let connector = model.connectors.connector(toolkit), connector.isCustom {
            CustomConnectorSheet(initial: connector)
        } else { legacyBody }
    }

    @ViewBuilder private var legacyBody: some View {
        @Bindable var connectors = model.connectors
        let connector = connectors.connector(toolkit)
        let name = connector?.name ?? toolkit
        let status = connector?.status
        let busy = connectors.busyToolkit == toolkit
        let isAuthorizing = connector?.author == nil && connectors.awaitingToolkit == toolkit
        let canManage = model.groupPermissions.managesItem(connector?.author) || isAuthorizing
        ZStack {
            InstantBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    HStack(spacing: AppSpace.s3) {
                        ConnectorLogo(toolkit: toolkit, name: name, logoURL: connector?.logoURL, size: 46)
                        Text(name).font(AppFont.h1)
                        Spacer()
                        if busy { ProgressView().controlSize(.small).tint(InstantStyle.forest) }
                        CircleButton(symbol: "xmark", label: String(localized: "Close")) { dismiss() }
                    }
                    if let description = connector?.description {
                        Text(description).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    }
                    StatusLine(text: connectors.statusText(toolkit), tone: status == .connected ? .normal : .muted)
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("connection.\(toolkit).status")
                    if connectors.isAvailable {
                        HStack(spacing: AppSpace.s4) {
                            if status != .connected, status == .disconnected || canManage {
                                Button(status == .expired ? String(localized: "Reconnect") : String(localized: "connections.connect", defaultValue: "Connect")) { connectors.connect(toolkit) }
                                    .buttonStyle(PrimaryButtonStyle()).fixedSize()
                                    .accessibilityIdentifier("connection.\(toolkit)")
                            }
                            Button("Refresh") { connectors.refreshStatus(toolkit, checkAuthorization: canManage) }
                                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).frame(minHeight: 44)
                                .accessibilityIdentifier("connection.\(toolkit).refresh")
                            if canManage && (status == .connected || status == .pending || status == .expired || isAuthorizing) {
                                Button("Disconnect", role: .destructive) { confirmingDisconnect = true }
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
        .confirmationDialog("Disconnect \(name)?", isPresented: $confirmingDisconnect, titleVisibility: .visible) {
            Button("Disconnect", role: .destructive) {
                guard model.groupPermissions.managesItem(connectors.connector(toolkit)?.author) || connectors.awaitingToolkit == toolkit else { return }
                connectors.disconnect(toolkit)
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Your agent will no longer be able to use this connection. You can connect it again later.")
        }
        .onChange(of: model.driveLinkContext) { _, _ in confirmingDisconnect = false }
        .sheet(item: $connectors.authorization, onDismiss: { connectors.refreshStatus(toolkit, checkAuthorization: true) }) { authorization in
            ConnectorAuthorizationSheet(url: authorization.url).ignoresSafeArea().swipeToDismiss()
        }
    }
}

struct GroupGoogleDriveStep: View {
    @Environment(AppModel.self) private var model
    @State private var setup: ConnectorsModel?
    let owner: String
    let next: () -> Void
    private let toolkit = "googledrive"

    var body: some View {
        VStack(spacing: 0) {
            TopBar(title: String(localized: "Google Drive"), onBack: nil, wrapsTitle: true) { EmptyView() }
            PanelScroll {
                Text("Use this Circle’s Google Drive files.")
                    .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                if let setup { connectButton(setup) }
                Button("Not now") {
                    setup?.pause()
                    next()
                }.buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("family.create.drive.skip")
            }
        }
        .padding(.top, AppSpace.s2)
        .background { InstantBackground() }
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .task { setup = model.groupSetupConnectors(owner: owner) }
    }

    private func connectButton(_ connector: ConnectorsModel) -> some View {
        @Bindable var connector = connector
        return VStack(alignment: .leading, spacing: AppSpace.s2) {
            Button("Connect Google Drive") { connector.connect(toolkit, displayName: String(localized: "Google Drive")) }
                .buttonStyle(PrimaryButtonStyle()).disabled(!connector.isAvailable || connector.isBusy)
                .accessibilityIdentifier("family.create.drive.connect")
            if connector.isBusy { ProgressView().controlSize(.small) }
            if let error = connector.error, connector.errorToolkit == toolkit {
                StatusLine(text: error, tone: .attention)
            }
        }
        .sheet(item: $connector.authorization, onDismiss: {
            connector.refreshStatus(toolkit, checkAuthorization: true)
            next()
        }) { authorization in
            ConnectorAuthorizationSheet(url: authorization.url).ignoresSafeArea().swipeToDismiss()
        }
    }
}

struct ConnectorAuthorizationSheet: UIViewControllerRepresentable {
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

/// Form values are memory-only. Saved secrets are never returned by the API.
private struct CustomConnectorSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var id: String
    @State private var name: String
    @State private var url = ""
    @State private var authType: String
    @State private var bearer = ""
    @State private var headers = [HeaderInput()]
    @State private var localError: String?
    @State private var confirmingDelete = false
    private struct HeaderInput: Identifiable { let id = UUID(); var name = ""; var value = "" }
    init(initial: ConnectorSummary? = nil) {
        _id = State(initialValue: initial?.customID ?? UUID().uuidString.lowercased())
        _name = State(initialValue: initial?.name ?? "")
        _authType = State(initialValue: initial?.authType ?? "none")
    }
    private var current: ConnectorSummary? { model.connectors.connectors.first { $0.customID == id } }
    private var canManage: Bool { current.map { model.groupPermissions.managesItem($0.author) } ?? true }
    private var toolkit: String { "mcp_" + id.replacingOccurrences(of: "-", with: "") }
    var body: some View {
        @Bindable var connectors = model.connectors
        NavigationStack {
            Form {
                Section {
                    Text("Impo connects to this remote MCP server to use its tools when you ask. Credentials stay on the Impo server.").font(AppFont.bodySmall)
                    TextField("Name", text: $name)
                    TextField(current?.url ?? "https://example.com/mcp", text: $url)
                        .textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
                        .accessibilityLabel(current == nil ? String(localized: "HTTPS MCP endpoint URL") : String(localized: "Replacement endpoint URL"))
                    if current != nil { Text("Leave the endpoint blank to keep it. A new endpoint requires new credentials.").font(AppFont.meta) }
                    Picker("Authentication", selection: $authType) {
                        Text("No authentication").tag("none")
                        Text("Bearer token").tag("bearer")
                        Text("Custom headers").tag("headers")
                        Text("OAuth").tag("oauth")
                    }
                    if authType == "bearer" {
                        SecureField(current == nil ? String(localized: "Bearer token") : String(localized: "Replacement bearer token (optional)"), text: $bearer)
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                    }
                    if authType == "headers" {
                        if let names = current?.headerNames, !names.isEmpty { Text("Configured: \(names.formatted(.list(type: .and))). Leave blank to keep them, or replace the full set.").font(AppFont.meta) }
                        ForEach($headers) { $header in
                            TextField("Header name", text: $header.name).textInputAutocapitalization(.never).autocorrectionDisabled()
                            SecureField("Header value", text: $header.value).textInputAutocapitalization(.never).autocorrectionDisabled()
                            if headers.count > 1 { Button("Remove header", role: .destructive) { headers.removeAll { $0.id == header.id } } }
                        }
                        Button("Add header") { headers.append(HeaderInput()) }.disabled(headers.count >= 16)
                    }
                    if authType == "oauth" { Text("Sign in through the provider, then return here. The server verifies authorization.").font(AppFont.meta) }
                }.disabled(!canManage || connectors.isBusy)
                if let current {
                    Section(String(localized: "connections.connection", defaultValue: "Connection")) {
                        Text("\(current.status.rawValue) · \(String(describing: current.toolCount ?? 0)) tools")
                        if let skipped = current.skippedTools, !skipped.isEmpty { Text(skippedTools(skipped)).font(AppFont.meta) }
                        if let tested = current.testedAt { Text("Last tested: \(tested)").font(AppFont.meta) }
                        if current.pendingEdit == true { Text("Changes are not active until the connection test succeeds.").font(AppFont.meta) }
                        if let error = current.error { Text(error).foregroundStyle(.red) }
                        if canManage {
                            Button("Test saved connection") { connectors.testCustom(current) }.disabled(connectors.isBusy)
                            Button("Delete connection", role: .destructive) { confirmingDelete = true }.disabled(connectors.isBusy)
                        }
                    }
                }
                Section {
                    if let error = localError ?? (connectors.errorToolkit == toolkit ? connectors.error : nil) { Text(error).foregroundStyle(.red) }
                    if canManage { Button(authType == "oauth" ? String(localized: "Sign in and save") : String(localized: "Test and save")) { save() }
                        .disabled(connectors.isBusy || name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || (current == nil && url.isEmpty))
                    }
                    if connectors.isBusy { ProgressView("Working…") }
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle(current == nil ? String(localized: "Add custom connector") : String(localized: "Manage connector"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() }.disabled(connectors.isBusy) } }
        }
        .interactiveDismissDisabled(connectors.isBusy)
        .onChange(of: authType) { _, _ in bearer = ""; headers = [HeaderInput()] }
        .onDisappear { bearer = ""; url = ""; headers = [HeaderInput()] }
        .onChange(of: model.connectors.accountScope) { _, _ in bearer = ""; url = ""; headers = [HeaderInput()]; dismiss() }
        .confirmationDialog("Delete this connection?", isPresented: $confirmingDelete, titleVisibility: .visible) {
            Button("Delete", role: .destructive) { if let current { connectors.deleteCustom(current) { dismiss() } } }
        } message: { Text("Your agent will lose access. Revoke API keys or grants at the provider if needed.") }
        .sheet(item: $connectors.authorization, onDismiss: { connectors.refreshStatus(toolkit) }) { authorization in
            ConnectorAuthorizationSheet(url: authorization.url).ignoresSafeArea().swipeToDismiss()
        }
    }
    private func skippedTools(_ tools: [SkippedTool]) -> String {
        let names = tools.prefix(5).map(\.name).formatted(.list(type: .and).locale(Locale(identifier: InterfaceLanguage.current)))
        return String(localized: "\(tools.count) tools can't be used: \(tools.count > 5 ? names + "…" : names)")
    }

    private func save() {
        let entries = headers.filter { !$0.name.isEmpty || !$0.value.isEmpty }
        let names = entries.map { $0.name.trimmingCharacters(in: .whitespaces) }
        guard entries.allSatisfy({ !$0.name.trimmingCharacters(in: .whitespaces).isEmpty && !$0.value.isEmpty }), Set(names.map { $0.lowercased() }).count == names.count else {
            localError = String(localized: "Each header needs a unique name and a value."); return
        }
        localError = nil
        let draft = CustomConnectorDraft(name: name, url: url.isEmpty ? nil : url, authType: authType,
            bearer: authType == "bearer" && !bearer.isEmpty ? bearer : nil,
            headers: authType == "headers" && !entries.isEmpty ? Dictionary(uniqueKeysWithValues: zip(names, entries.map(\.value))) : nil)
        model.connectors.saveCustom(id: id, draft: draft, revision: current?.revision)
        bearer = ""; url = ""; headers = [HeaderInput()]
    }
}
