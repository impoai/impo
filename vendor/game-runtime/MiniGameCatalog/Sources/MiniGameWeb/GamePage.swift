import Foundation

public struct GamePage: Sendable {
    public struct Served: Sendable, Equatable {
        public let status: Int
        public let mime: String
        public let body: Data
        public let headers: [String: String]
    }

    public static let scheme = "impo-game"

    public let origin: String
    private let files: [String: Data]
    private let modules: [String]
    private let runtime: Data
    private let bridge: Data
    private let launch: String
    private let assetAccess: Bool
    let camera: Bool
    private let offline: Bool
    public enum EngineKind: Sendable { case godot, tracking }
    private let engine: (@Sendable (String) -> Data?)?
    private let engineKind: EngineKind
    var usesEngine: Bool { engine != nil && engineKind == .godot }

    public init(origin: String, files: [String: Data], runtime: Data, bridge: Data, launch: String, assetAccess: Bool = false,
                camera: Bool = false, offline: Bool = false, engineKind: EngineKind = .godot, engine: (@Sendable (String) -> Data?)? = nil) {
        self.origin = origin
        self.files = files
        self.runtime = runtime
        self.bridge = bridge
        self.launch = launch
        self.assetAccess = assetAccess
        self.camera = camera
        self.offline = offline
        self.engineKind = engineKind
        self.engine = engine
        modules = files.keys.filter { $0.hasSuffix(".js") || $0.hasSuffix(".json") }.sorted()
    }

    public static func randomOrigin() -> String {
        var generator = SystemRandomNumberGenerator()
        let bytes = (0..<16).map { _ in UInt8.random(in: .min ... .max, using: &generator) }
        return scheme + "://g" + bytes.map { String(format: "%02x", $0) }.joined()
    }

    public var entry: URL { URL(string: origin + "/")! }

    public func serve(_ address: String?, method: String?) -> Served {
        guard method == "GET", let address, address.hasPrefix(origin + "/") else { return Self.refused }
        let path = String(address.dropFirst(origin.count))
        guard !path.contains("?"), !path.contains("#") else { return Self.refused }
        switch path {
        case "/": return text(200, "text/html", page(), policy)
        case "/bridge.js": return Served(status: 200, mime: Self.script, body: bridge, headers: Self.common)
        case "/launch.js": return text(200, Self.script, "window.__igLaunch = " + launch + ";\n")
        case "/runtime.js": return Served(status: 200, mime: Self.script, body: runtime, headers: Self.common)
        case "/boot.js": return text(200, Self.script, "__igBoot();\n")
        default: break
        }
        if path.hasPrefix("/m/") {
            let file = String(path.dropFirst(3))
            guard modules.contains(file), let bytes = files[file] else { return Self.missing }
            return text(200, Self.script, module(file, bytes))
        }
        if path.hasPrefix("/engine/") {
            let file = String(path.dropFirst(8))
            guard (engineKind == .godot ? Self.engineFiles : Self.trackingFiles).contains(file), let bytes = engine?(file) else { return Self.missing }
            return Served(status: 200, mime: file.hasSuffix(".wasm") ? "application/wasm" : file.hasSuffix(".bin") ? "application/octet-stream" : Self.script, body: bytes,
                          headers: Self.common.merging(Self.shared) { $1 })
        }
        if path.hasPrefix("/pack/") {
            let file = String(path.dropFirst(6))
            guard !modules.contains(file), let bytes = files[file] else { return Self.missing }
            return Served(status: 200, mime: Self.mime(file), body: bytes, headers: Self.common.merging(Self.shared) { $1 })
        }
        return Self.missing
    }

    private var policy: [String: String] {
        guard assetAccess else { return Self.policy }
        var policy = Self.policy
        policy["Content-Security-Policy"] = policy["Content-Security-Policy"]?.replacingOccurrences(of: "connect-src https: wss:", with: "connect-src \(origin) https: wss:")
        if usesEngine {
            policy["Content-Security-Policy"] = policy["Content-Security-Policy"]?.replacingOccurrences(of: "script-src 'self'", with: "script-src 'self' 'wasm-unsafe-eval'")
        }
        if camera || offline {
            policy["Content-Security-Policy"] = policy["Content-Security-Policy"]?
                .replacingOccurrences(of: " https: wss:;", with: ";").replacingOccurrences(of: " https:;", with: ";")
        }
        if camera {
            // A page that sees the camera reaches no server. WebKit gives a camera only to a page with an origin of its
            // own. This origin is random, belongs to one run and keeps nothing.
            policy["Content-Security-Policy"] = policy["Content-Security-Policy"]?
                .replacingOccurrences(of: "sandbox allow-scripts", with: "sandbox allow-scripts allow-same-origin")
            policy["Permissions-Policy"] = policy["Permissions-Policy"]?.replacingOccurrences(of: "camera=()", with: "camera=(self)")
        }
        return policy
    }

    private func page() -> String {
        var html = "<!doctype html><html><head><meta charset=\"utf-8\">"
        html += "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no,viewport-fit=cover\">"
        html += "</head><body><canvas id=\"screen\"></canvas>"
        html += "<script src=\"/bridge.js\"></script><script src=\"/launch.js\"></script><script src=\"/runtime.js\"></script>"
        if engine != nil { html += "<script src=\"/engine/\(engineKind == .godot ? "godot" : "tracking").js\"></script>" }
        for file in modules { html += "<script src=\"/m/" + file + "\"></script>" }
        html += "<script src=\"/boot.js\"></script></body></html>"
        return html
    }

    private func module(_ file: String, _ bytes: Data) -> String {
        var source = String(decoding: bytes, as: UTF8.self)
        if source.hasPrefix("\u{FEFF}") { source.removeFirst() }
        let name = Self.literal(file)
        if file.hasSuffix(".json") { return "__igDefineJson(" + name + ", " + Self.literal(source) + ");\n" }
        return "__igDefine(" + name + ", function (require, module, exports, __filename, __dirname) {\n" + source + "\n});\n"
    }

    private func text(_ status: Int, _ mime: String, _ body: String, _ extra: [String: String] = [:]) -> Served {
        Served(status: status, mime: mime, body: Data(body.utf8), headers: Self.common.merging(extra) { $1 })
    }

    static func literal(_ value: String) -> String {
        let data = try? JSONSerialization.data(withJSONObject: value, options: [.fragmentsAllowed, .withoutEscapingSlashes])
        return data.map { String(decoding: $0, as: UTF8.self) } ?? "\"\""
    }

    private static let script = "text/javascript"
    static let engineFiles: Set = ["godot.js", "godot.wasm", "godot.audio.worklet.js", "godot.audio.position.worklet.js"]
    static let trackingFiles: Set = ["tracking.js", "vision-body.bin", "vision-hand-detector.bin", "vision-hand-landmark.bin"]
    private static let common = ["Cache-Control": "no-store", "X-Content-Type-Options": "nosniff", "Referrer-Policy": "no-referrer"]
    private static let shared = ["Access-Control-Allow-Origin": "*"]
    static let contentRules = """
    [
      {"trigger":{"url-filter":".*"},"action":{"type":"block"}},
      {"trigger":{"url-filter":"^\(scheme):"},"action":{"type":"ignore-previous-rules"}},
      {"trigger":{"url-filter":"^https:","resource-type":["fetch","image","media","font"]},"action":{"type":"ignore-previous-rules"}},
      {"trigger":{"url-filter":"^wss:","resource-type":["websocket"]},"action":{"type":"ignore-previous-rules"}},
      {"trigger":{"url-filter":".*"},"action":{"type":"block-cookies"}}
    ]
    """
    /// The same rules without the two that let a game reach servers.
    static let cameraRules = contentRules.split(separator: "\n").filter { !$0.contains("^https:") && !$0.contains("^wss:") }
        .joined(separator: "\n")
    public static let policy = [
        "Permissions-Policy": "accelerometer=(), camera=(), display-capture=(), geolocation=(), gyroscope=(), magnetometer=(), " +
            "microphone=(), payment=(), publickey-credentials-get=(), screen-wake-lock=(), web-share=(), xr-spatial-tracking=()",
        "Content-Security-Policy": [
        "default-src 'none'", "script-src 'self'", "style-src 'none'", "img-src 'self' data: blob: https:", "media-src 'self' data: blob: https:",
        "font-src 'self' https:", "connect-src https: wss:", "frame-src 'none'", "child-src 'none'", "worker-src 'none'", "object-src 'none'",
        "manifest-src 'none'", "base-uri 'none'", "form-action 'none'", "sandbox allow-scripts",
        "require-trusted-types-for 'script'", "trusted-types 'none'"
        ].joined(separator: "; ")
    ]
    static let refused = Served(status: 403, mime: "text/plain", body: Data(), headers: common)
    static let missing = Served(status: 404, mime: "text/plain", body: Data(), headers: common)

    static func mime(_ path: String) -> String {
        switch path.split(separator: ".").last?.lowercased() {
        case "png": "image/png"
        case "jpg", "jpeg": "image/jpeg"
        case "webp": "image/webp"
        case "mp3": "audio/mpeg"
        case "wav": "audio/wav"
        default: "application/octet-stream"
        }
    }
}
