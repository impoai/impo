#if DEBUG
import SwiftUI
import InstantClient

/// Synthetic transport exercises the production request line, reply status line,
/// connection line and continuation handlers. `--fixture-stopped-reply` adds a
/// stopped reply; `--fixture-offline` makes history unreachable.
struct DeviceRecoveryFixture: View {
    @Environment(\.scenePhase) private var phase
    @State private var app: AppModel

    init() {
        let defaults = UserDefaults(suiteName: "DeviceRecoveryFixture")!
        defaults.removePersistentDomain(forName: "DeviceRecoveryFixture")
        defaults.set(true, forKey: "instant.device.healthEnabled")
        defaults.set(true, forKey: "instant.healthPermissionReviewed.v1")
        ConversationStore(scope: "http://127.0.0.1:39964|instant-dev-alice").reset()
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [DeviceRecoveryFixtureProtocol.self]
        let app = AppModel(defaults: defaults, session: URLSession(configuration: config))
        app.backendURL = "http://127.0.0.1:39964"
        app.useLiveBackend = true
        _app = State(initialValue: app)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            Text("Main Chat").font(AppFont.h2).padding(.horizontal, AppSpace.s4)
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s4) {
                    Text("Read my Health data for yesterday.").font(AppFont.body)
                    ForEach(app.messages.filter { $0.role == "assistant" }) { message in
                        VStack(alignment: .leading, spacing: AppSpace.s2) {
                            if !message.text.isEmpty {
                                Text(message.text).font(AppFont.body)
                                    .accessibilityIdentifier(message.id == "fixture-original" ? "deviceRecovery.fixture.original" : "deviceRecovery.fixture.reply")
                            }
                            if let notice = message.replyNotice { ReplyStatusLine(text: notice) }
                            ForEach(app.deviceRecoveries.recoveries.filter { $0.messageId == message.id }) { DeviceRequestLine(recovery: $0) }
                        }
                    }
                }.frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, AppSpace.s4)
            }.defaultScrollAnchor(.bottom).accessibilityIdentifier("deviceRecovery.fixture.scroll")
            if let state = app.connection { ConversationConnectionLine(state: state) { app.retry() }.padding(.horizontal, AppSpace.s4) }
            Text("Chat or hold to speak…").font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: 16)
                .padding(.horizontal, AppSpace.s4)
        }
        .padding(.vertical, AppSpace.s4)
        .background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
        .environment(app)
        .task(id: phase == .active) {
            guard phase == .active else { app.suspendStream(); return }
            await app.restoreConversation()
            while !Task.isCancelled {
                await app.refreshDeviceRecoveries()
                do { try await Task.sleep(for: .seconds(1)) } catch { return }
            }
        }
    }
}

private final class RecoveryFixtureState: @unchecked Sendable {
    let lock = NSLock()
    var status = "pending"
    var started: Date?
    var continuationAttempts = 0
}

private final class DeviceRecoveryFixtureProtocol: URLProtocol, @unchecked Sendable {
    static let state = RecoveryFixtureState()
    override class func canInit(with request: URLRequest) -> Bool { request.url?.port == 39964 }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        Self.state.lock.lock()
        defer { Self.state.lock.unlock() }
        let path = request.url!.path
        let wrongDevice = ProcessInfo.processInfo.arguments.contains("--recovery-wrong-device")
        let unavailable = ProcessInfo.processInfo.arguments.contains("--recovery-unavailable")
        let uncertain = ProcessInfo.processInfo.arguments.contains("--recovery-uncertain-running")
        if path.hasSuffix("/continue") {
            Self.state.continuationAttempts += 1
            Self.state.status = "running"
            if !uncertain || Self.state.continuationAttempts > 1 { Self.state.started = Date() }
        }
        if path.hasSuffix("/cancel") { Self.state.status = "cancelled" }
        if Self.state.status == "running", let started = Self.state.started, Date().timeIntervalSince(started) > 1 { Self.state.status = "completed" }
        var record: [String: Any] = ["id": "fixture-health", "conversationId": "fixture-main", "messageId": "fixture-original", "deviceId": wrongDevice ? "other-phone" : "fixture-phone",
            "toolName": "impo_get_health_summary", "title": "Read your Health data", "detail": "Your iPhone is needed to finish yesterday's Health request.",
            "status": Self.state.status, "createdAt": "2026-10-16T10:00:00Z", "expiresAt": "2026-10-23T10:00:00Z"]
        if Self.state.continuationAttempts > 0 { record["submissionId"] = "fixture-submission" }
        let result: [String: Any]
        var status = 200
        switch path {
        case "/api/v1/devices/register": result = ["deviceId": "fixture-phone"]
        case "/api/v1/devices/fixture-phone/tool-invocations": result = ["invocations": []]
        case "/api/v1/device-recoveries":
            if unavailable { status = 503; result = ["error": ["code": "unavailable", "message": "Try again later", "retryable": true]] }
            else { result = ["recoveries": ["pending", "running"].contains(Self.state.status) ? [record] : []] }
        case "/api/v1/device-recoveries/fixture-health/continue":
            if uncertain && Self.state.continuationAttempts == 1 {
                status = 503; result = ["error": ["code": "unavailable", "message": "Continue wasn't confirmed. Try again.", "retryable": true]]
            } else { status = 202; result = ["recovery": record, "messageId": "fixture-message", "submissionId": "fixture-submission"] }
        case "/api/v1/device-recoveries/fixture-health/cancel": result = ["recovery": record]
        case "/api/v1/conversation" where ProcessInfo.processInfo.arguments.contains("--fixture-offline"):
            status = 400; result = ["error": ["code": "unavailable", "message": "Synthetic outage", "retryable": false]]
        case "/api/v1/conversation":
            // The request appears under the reply whose device read timed out.
            var messages: [[String: Any]] = [["id": "fixture-original", "role": "assistant", "sequence": 1,
                "text": "I couldn't read your Health data in time.", "status": "completed", "createdAt": "2026-10-16T10:00:00Z"]]
            if ProcessInfo.processInfo.arguments.contains("--fixture-stopped-reply") {
                messages.append(["id": "fixture-stopped", "role": "assistant", "sequence": messages.count + 1, "text": "", "status": "cancelled", "createdAt": "2026-10-16T10:00:30Z"])
            }
            if Self.state.started != nil { messages.append(["id": "fixture-reply", "role": "assistant",
                "text": "Your Health request continued. This is a synthetic preview.", "status": "completed", "createdAt": "2026-10-16T10:01:00Z", "sequence": messages.count + 1]) }
            result = ["conversationId": "fixture-main", "messages": messages, "activeSubmissions": [], "hasMore": false, "nextAfterSequence": messages.count]
        default: result = [:]
        }
        let bytes = try! JSONSerialization.data(withJSONObject: result)
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil,
            headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: bytes)
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
#endif
