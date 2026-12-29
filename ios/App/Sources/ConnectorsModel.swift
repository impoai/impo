import Foundation
import CryptoKit
import Observation
import InstantClient

struct ConnectorAuthorization: Identifiable {
    let id = UUID()
    let toolkit: String
    let url: URL
}

/// The server's connector shelf and this user's connections. OAuth credentials stay on the
/// server; the browser URL is kept only in memory. One operation runs at a time.
@MainActor @Observable
final class ConnectorsModel {
    private(set) var connectors: [ConnectorSummary] = []
    /// The server's count of connections that need reconnecting; never counted here.
    private(set) var expiredCount = 0
    private(set) var loaded = false
    private(set) var customAvailable = false
    private(set) var catalogUnavailable = false
    private(set) var accountScope = UUID()
    private(set) var isBusy = false
    private(set) var isRefreshingShelf = false
    private(set) var busyToolkit: String?
    private(set) var error: String?
    private(set) var errorToolkit: String?
    var authorization: ConnectorAuthorization?
    private(set) var awaitingToolkit: String?
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var operation = UUID()
    @ObservationIgnored private var foreground = true
    @ObservationIgnored private var context: Context?
    @ObservationIgnored private var lastShelfRead: [String: Date] = [:]
    @ObservationIgnored var applied: ((Int?) -> Void)?
    @ObservationIgnored private let session: URLSession
    @ObservationIgnored private let defaults: UserDefaults

    // identityTag exists only for the change-detection in configure(); the
    // token provider itself isn't Equatable (it may fetch a fresh token per call).
    private struct Context: Equatable {
        let endpoint: URL
        let identityTag: String
        let tokenProvider: any InstantTokenProvider
        /// The active context's owner (contracts/family.md); part of identityTag, which the equality reads.
        var ownerID: String? = nil
        static func == (lhs: Context, rhs: Context) -> Bool {
            lhs.endpoint == rhs.endpoint && lhs.identityTag == rhs.identityTag && lhs.ownerID == rhs.ownerID
        }
        var cacheKey: String {
            let scope = "\(endpoint.absoluteString)|\(identityTag)|\(ownerID ?? "personal")"
            return "instant.connectorShelf." + SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
        }
    }

    init(session: URLSession = .shared, defaults: UserDefaults = .standard) {
        self.session = session
        self.defaults = defaults
    }

    private func client(_ context: Context) -> InstantClient {
        InstantClient(baseURL: context.endpoint, tokenProvider: context.tokenProvider, session: session, ownerID: context.ownerID)
    }

    /// Stored, not computed over the ignored client, so the screen updates when it changes (docs/ios-rendering.md rule 9).
    private(set) var isAvailable = false

    func connector(_ toolkit: String) -> ConnectorSummary? { connectors.first { $0.toolkit == toolkit } }

    /// Connected or in-progress apps, in the server's order: connections that need reconnecting
    /// lead it (contracts/client-protocol.md, Needs attention).
    var active: [ConnectorSummary] {
        connectors.filter { $0.isCustom || $0.status != .disconnected || awaitingToolkit == $0.toolkit }
    }
    /// The red notice above the list, e.g. "2 connections need reconnecting"; nil when none do.
    var attentionNotice: String? {
        expiredCount == 0 ? nil : expiredCount == 1 ? String(localized: "1 connection needs reconnecting") : String(localized: "\(String(describing: expiredCount)) connections need reconnecting")
    }
    var suggested: [ConnectorSummary] { connectors.filter { $0.featured && $0.status == .disconnected && awaitingToolkit != $0.toolkit } }

    func search(_ query: String) -> [ConnectorSummary] {
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return connectors.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending } }
        return connectors
            .filter { $0.name.localizedCaseInsensitiveContains(text) || $0.toolkit.localizedCaseInsensitiveContains(text) || ($0.description?.localizedCaseInsensitiveContains(text) ?? false) }
            .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    func statusText(_ toolkit: String) -> String {
        guard isAvailable else { return String(localized: "Enable Live chat to connect apps.") }
        let connection = connector(toolkit)
        if awaitingToolkit == toolkit && connection?.status != .connected { return String(localized: "Waiting for authorization") }
        switch connection?.status {
        case .connected: return connection?.email ?? String(localized: "connections.connected", defaultValue: "Connected")
        case .pending: return String(localized: "Waiting for authorization")
        case .expired: return String(localized: "Connection expired · connect again")
        case .disconnected: return String(localized: "Not connected")
        case nil: return isBusy ? String(localized: "Checking connection…") : String(localized: "Connection not checked")
        }
    }

    func configure(endpoint: URL?, identityTag: String, tokenProvider: any InstantTokenProvider, ownerID: String? = nil) {
        let next = endpoint.map { Context(endpoint: $0, identityTag: identityTag, tokenProvider: tokenProvider, ownerID: ownerID) }
        guard next != context else { return }
        stop()
        context = next
        accountScope = UUID()
        isAvailable = next != nil
        let kept = next.flatMap { defaults.data(forKey: $0.cacheKey) }.flatMap { try? JSONDecoder().decode(ConnectorList.self, from: $0) }
        showShelf(kept)
        authorization = nil
        awaitingToolkit = nil
        clearError()
    }

    func resume() {
        foreground = true
    }

    @discardableResult
    func pause() -> Task<Void, Never>? {
        foreground = false
        let pending = task
        stop()
        return pending
    }

    /// Load the shelf with this user's statuses. Never starts OAuth.
    @discardableResult
    func reload(ifStale: Bool = false) -> Task<Void, Never>? {
        guard let context, foreground else { return nil }
        if let task { return task }
        if ifStale, loaded, let last = lastShelfRead[context.cacheKey], Date().timeIntervalSince(last) < 120 { return nil }
        let token = begin(nil)
        let refresh = Task { [self] in
            defer { finish(token) }
            do {
                try await readShelf(context, token, reconcileAuthorization: false)
            } catch {
                guard current(context, token) else { return }
                if let error = error as? InstantAPIError, [401, 403].contains(error.statusCode) {
                    defaults.removeObject(forKey: context.cacheKey)
                    showShelf(nil)
                }
                fail(nil, String(localized: "Couldn't load apps. Check your server connection and try again."))
            }
        }
        task = refresh
        return refresh
    }

    func connect(_ toolkit: String, displayName: String? = nil) {
        guard let context, foreground, !isBusy else { return }
        let token = begin(toolkit)
        task = Task { [self] in
            defer { finish(token) }
            do {
                let response = try await client(context).connectConnector(toolkit)
                try check(context, token)
                guard let parts = URLComponents(string: response.redirectURL),
                      parts.scheme?.lowercased() == "https", let host = parts.host, !host.isEmpty,
                      parts.user == nil, parts.password == nil, let url = parts.url else {
                    throw URLError(.badURL)
                }
                awaitingToolkit = toolkit
                authorization = ConnectorAuthorization(toolkit: toolkit, url: url)
            } catch {
                if current(context, token) { fail(toolkit, String(localized: "Couldn't open \(displayName ?? name(toolkit)) authorization. Try again.")) }
            }
        }
    }

    /// Check immediately, then poll for at most one minute in the foreground.
    /// Closing Safari never means the account is connected.
    func refreshStatus(_ toolkit: String, checkAuthorization: Bool = false) {
        if let connector = connector(toolkit), connector.isCustom { refreshCustom(connector); return }
        guard let context, foreground else { return }
        let token = begin(toolkit)
        task = Task { [self] in
            defer { finish(token) }
            do {
                let deadline = Date().addingTimeInterval(60)
                let api = client(context)
                var result = try await (checkAuthorization ? api.refreshConnector(toolkit) : api.connectorStatus(toolkit))
                try check(context, token)
                apply(toolkit, result)
                while result.status == .pending && Date() < deadline {
                    isBusy = false
                    try await Task.sleep(for: .seconds(3))
                    try check(context, token)
                    guard Date() < deadline else { break }
                    isBusy = true
                    result = try await api.refreshConnector(toolkit)
                    try check(context, token)
                    apply(toolkit, result)
                }
            } catch {
                if current(context, token) { fail(toolkit, String(localized: "Couldn't verify \(String(describing: name(toolkit))). Check your server connection and tap Refresh.")) }
            }
        }
    }

    func disconnect(_ toolkit: String) {
        guard let context, foreground, !isBusy else { return }
        let token = begin(toolkit)
        task = Task { [self] in
            defer { finish(token) }
            do {
                let result = try await client(context).disconnectConnector(toolkit)
                try check(context, token)
                apply(toolkit, result)
            } catch {
                if current(context, token) { fail(toolkit, GroupPermissions.refusal(error, fallback: String(localized: "Couldn't disconnect \(String(describing: name(toolkit))). Tap Refresh to check its status before trying again."))) }
            }
        }
    }

    func saveCustom(id: String, draft: CustomConnectorDraft, revision: Int?) {
        customCommand(id: id) { api in
            let staged = try await api.saveCustomConnector(id, draft: draft, requestID: UUID().uuidString, revision: revision)
            try Task.checkCancellation()
            guard let revision = staged.revision else { throw URLError(.badServerResponse) }
            return try await api.controlCustomConnector(id, authorize: draft.authType == "oauth", revision: revision)
        }
    }

    func testCustom(_ connector: ConnectorSummary) {
        guard let id = connector.customID, let revision = connector.revision else { return }
        customCommand(id: id) { try await $0.controlCustomConnector(id, authorize: false, revision: revision) }
    }

    func deleteCustom(_ connector: ConnectorSummary, done: @escaping () -> Void) {
        guard let context, foreground, !isBusy, let id = connector.customID, let revision = connector.revision else { return }
        let token = begin(connector.toolkit)
        task = Task { [self] in
            defer { finish(token) }
            do {
                try await client(context).deleteCustomConnector(id, revision: revision)
                try check(context, token)
                connectors.removeAll { $0.customID == id }
                keepShelf(context)
                try await readShelf(context, token)
                done()
            } catch { if current(context, token) { fail(connector.toolkit, GroupPermissions.refusal(error, fallback: String(localized: "Couldn't delete this connection. Refresh before trying again."))) } }
        }
    }

    private func customCommand(id: String, run: @escaping (InstantClient) async throws -> CustomConnectorControl) {
        guard let context, foreground, !isBusy else { return }
        let toolkit = "mcp_" + id.replacingOccurrences(of: "-", with: "").lowercased()
        let token = begin(toolkit)
        task = Task { [self] in
            defer { finish(token) }
            do {
                let result = try await run(client(context))
                try check(context, token)
                if let redirect = result.redirectURL {
                    guard let parts = URLComponents(string: redirect), parts.scheme == "https", parts.host != nil,
                          parts.user == nil, parts.password == nil, let url = parts.url else { throw URLError(.badURL) }
                    awaitingToolkit = toolkit
                    authorization = ConnectorAuthorization(toolkit: toolkit, url: url)
                }
                try await readShelf(context, token)
            } catch {
                guard current(context, token) else { return }
                // Recover the server revision even when an operation response was lost.
                try? await readShelf(context, token)
                if current(context, token) { fail(toolkit, String(localized: "Couldn't complete this connection. Review its status and try again.")) }
            }
        }
    }

    private func readShelf(_ context: Context, _ token: UUID, reconcileAuthorization: Bool = true) async throws {
        try check(context, token)
        let (shelf, version) = try await DataVersion.read { try await client(context).connectors() }
        try check(context, token)
        showShelf(shelf)
        keepShelf(context)
        lastShelfRead[context.cacheKey] = .now
        applied?(version)
        if reconcileAuthorization, let awaitingToolkit, connector(awaitingToolkit)?.status != .pending { self.awaitingToolkit = nil }
    }

    private func showShelf(_ shelf: ConnectorList?) {
        let items = shelf?.connectors ?? []
        if connectors != items { connectors = items }
        if expiredCount != (shelf?.expired ?? 0) { expiredCount = shelf?.expired ?? 0 }
        if customAvailable != (shelf?.customAvailable ?? false) { customAvailable = shelf?.customAvailable ?? false }
        if catalogUnavailable != (shelf?.catalogUnavailable ?? false) { catalogUnavailable = shelf?.catalogUnavailable ?? false }
        if loaded != (shelf != nil) { loaded = shelf != nil }
    }

    private func keepShelf(_ context: Context) {
        let shelf = ConnectorList(connectors: connectors, expired: expiredCount, customAvailable: customAvailable, catalogUnavailable: catalogUnavailable)
        guard let data = try? JSONEncoder().encode(shelf) else { return }
        defaults.set(data, forKey: context.cacheKey)
    }

    private func refreshCustom(_ connector: ConnectorSummary) {
        guard let context, foreground else { return }
        let token = begin(connector.toolkit)
        task = Task { [self] in
            defer { finish(token) }
            do {
                let deadline = Date().addingTimeInterval(60)
                repeat {
                    try await readShelf(context, token)
                    guard self.connector(connector.toolkit)?.status == .pending, Date() < deadline else { break }
                    isBusy = false
                    try await Task.sleep(for: .seconds(3))
                    try check(context, token)
                } while true
                awaitingToolkit = nil
            } catch { if current(context, token) { fail(connector.toolkit, String(localized: "Couldn't refresh this connection.")) } }
        }
    }

    private func name(_ toolkit: String) -> String { connector(toolkit)?.name ?? toolkit }

    private func apply(_ toolkit: String, _ value: ConnectorStatus) {
        if let index = connectors.firstIndex(where: { $0.toolkit == toolkit }) {
            connectors[index] = connectors[index].with(value)
        }
        if value.status == .pending { awaitingToolkit = toolkit } else if awaitingToolkit == toolkit { awaitingToolkit = nil }
        if value.status != .pending, authorization?.toolkit == toolkit { authorization = nil }
    }

    private func fail(_ toolkit: String?, _ message: String) {
        error = message
        errorToolkit = toolkit
    }

    private func clearError() {
        error = nil
        errorToolkit = nil
    }

    private func begin(_ toolkit: String?) -> UUID {
        stop()
        isBusy = toolkit != nil
        isRefreshingShelf = toolkit == nil
        busyToolkit = toolkit
        clearError()
        return operation
    }

    private func stop() {
        operation = UUID()
        task?.cancel()
        task = nil
        isBusy = false
        isRefreshingShelf = false
        busyToolkit = nil
    }

    private func current(_ context: Context, _ token: UUID) -> Bool {
        !Task.isCancelled && foreground && operation == token && self.context == context
    }

    private func check(_ context: Context, _ token: UUID) throws {
        guard current(context, token) else { throw CancellationError() }
    }

    private func finish(_ token: UUID) {
        guard operation == token else { return }
        isBusy = false
        isRefreshingShelf = false
        busyToolkit = nil
        task = nil
    }
}
