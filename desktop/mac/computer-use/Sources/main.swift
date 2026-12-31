// Impo Computer Use — the small macOS app that holds the hands' two permissions.
//
// macOS grants Screen Recording and Accessibility to the *responsible process*: whatever
// LaunchServices started. A child process the desktop app spawns is attributed to the app;
// this bundle, started through `open`, is responsible for itself, so the panes list
// "Impo Computer Use" and the app itself never holds either grant. (Qt's write-up "The
// Curious Case of the Responsible Process" explains the attribution; the same arrangement
// is what Codex's "Codex Computer Use.app" does.)
//
// What it does: a loopback HTTP server the Electron shell talks to (src/mac-helper.ts), with
// a token read from a file the shell writes, the bound port written back to a file:
//
//   GET  /status       → { screen: "granted"|"denied"|"unknown", screen_detail, capture, accessibility: bool,
//                          microphone: "granted"|"denied"|"unknown", pid, version, display }
//                        — `capture` is "ScreenCaptureKit" (macOS 14+) or "CoreGraphics"
//   POST /request      { what: "screen"|"accessibility"|"microphone", pane?: bool } → the system's dialog, the pane
//   POST /screenshot   { width?, height?, max_pixels?, format?: "png"|"jpeg", quality? }
//                      → { base64, mime, width, height, screen: { width, height }, scale, capture }
//   GET  /windows      → { windows: [{ id, pid, app, bundle_id, title, bounds: [x, y, w, h], layer, on_screen }] }
//                      the windows on screen, front to back — the runtime's window mode lists them here
//   POST /window       { id, max_pixels?, format?: "png"|"jpeg", quality? }
//                      → { base64, mime, width, height, window: { id, x, y, width, height }, scale, capture }
//                      one window's own pixels (no shadow) and its frame in points; 404 when it is gone
//   POST /execute      { action, x?, y?, x2?, y2?, dy?, text?, submit?, clear?, keys?, seconds? }
//                      → { ok: true, note } — the operator's vocabulary, coordinates in points;
//                      `press` holds keys down across the actions that follow, `release` lets go
//   POST /audio/start  { directory, part_seconds?, microphone? } → the recorder's status (AudioCapture.swift):
//                      Rewind on this Mac — the system audio stream mixed with the microphone, written
//                      as numbered AAC parts into `directory` for the shell to upload
//   GET  /audio/status → { recording, parts: [{ sequence, file, started_at, ended_at, bytes }], level,
//                          system_audio, microphone, error, last_audio_at }
//   POST /audio/stop   → the status after the last part is finished
//   POST /quit         → { ok: true }, then the process ends
//
// Errors are 4xx/5xx with { error, message }: 403 `screen_denied` / `accessibility_denied`
// when a grant is missing, 500 `screenshot_failed` with the capture layer's own words
// (ScreenCapture.swift) when the picture could not be taken. The process ends by itself when
// the parent (--parent-pid) is gone, so a crashed shell leaves nothing behind.
//
// Arguments: --token-file <path>  --port-file <path>  --parent-pid <pid>  [--version]
// Built by build.sh with plain swiftc: Foundation, Network, CoreGraphics, AppKit,
// ScreenCaptureKit; no packages.

import AppKit
import Foundation

let arguments = CommandLine.arguments

func argument(_ name: String) -> String? {
    guard let index = arguments.firstIndex(of: name), index + 1 < arguments.count else { return nil }
    return arguments[index + 1]
}

let bundleVersion = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) ?? "0"

if arguments.contains("--version") {
    print(bundleVersion)
    exit(0)
}

var token = ""
if let tokenFile = argument("--token-file"), let text = try? String(contentsOfFile: tokenFile, encoding: .utf8) {
    token = text.trimmingCharacters(in: .whitespacesAndNewlines)
}
if token.isEmpty {
    FileHandle.standardError.write(Data("Impo Computer Use: --token-file <path> with a non-empty token is required\n".utf8))
    exit(2)
}

let service = Service(token: token, version: bundleVersion)
let queue = DispatchQueue(label: "ai.impo.desktop.computer-use.http")
func makeServer() -> HTTPServer {
    do {
        return try HTTPServer(queue: queue) { request, reply in service.handle(request, reply: reply) }
    } catch {
        FileHandle.standardError.write(Data("Impo Computer Use: no listener: \(error)\n".utf8))
        exit(1)
    }
}
let server = makeServer()

server.onReady = { port in
    let line = "{\"port\":\(port),\"pid\":\(getpid()),\"version\":\"\(bundleVersion)\"}"
    if let portFile = argument("--port-file") {
        do {
            // atomic, so the shell never reads a half-written file
            try Data((line + "\n").utf8).write(to: URL(fileURLWithPath: portFile), options: .atomic)
        } catch {
            FileHandle.standardError.write(Data("Impo Computer Use: could not write \(portFile): \(error)\n".utf8))
        }
    }
    print(line)
    fflush(stdout)
}
server.onFailure = { message in
    FileHandle.standardError.write(Data("Impo Computer Use: \(message)\n".utf8))
    exit(1)
}
server.start()

// The shell that started us: when it is gone, so are we (a crashed shell, a force quit).
// Kept in a global so the timer lives as long as the process.
let parentWatch: DispatchSourceTimer? = {
    guard let text = argument("--parent-pid"), let parent = Int32(text), parent > 1 else { return nil }
    let timer = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
    timer.schedule(deadline: .now() + 2, repeating: 2)
    timer.setEventHandler {
        if kill(parent, 0) != 0 && errno == ESRCH {
            AudioRecorder.shared.stop()
            exit(0)
        }
    }
    timer.resume()
    return timer
}()

// LSUIElement in Info.plist keeps us out of the Dock; the run loop is for the permission
// dialogs and NSWorkspace. Everything else happens on the server's queue.
let application = NSApplication.shared
_ = application.setActivationPolicy(.accessory)
application.run()
