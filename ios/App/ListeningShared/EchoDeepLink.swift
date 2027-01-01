import Foundation

/// `impo://rewind/start?hours=N` starts a Rewind of N hours (1, 2, 3 or 8) as soon as the watch app opens.
/// Shared by the complication (which only builds the link) and the watch app (which parses it).
enum EchoDeepLink {
    static let continuous = URL(string: "impo://rewind/record")!
    static let question = URL(string: "impo://ask/record")!
    static func isQuestion(_ url: URL) -> Bool { url.scheme == "impo" && url.host == "ask" && url.path == "/record" }
    static let allowedHours = [1, 2, 3, 8]

    static func start(hours: Int) -> URL { URL(string: "impo://rewind/start?hours=\(hours)")! }
    /// Opens the watch app without starting anything, for a paused Rewind's complication.
    static let open = URL(string: "impo://rewind/open")!

    static func hours(from url: URL) -> Int? {
        guard url.scheme == "impo", let host = url.host, ["rewind", "echo"].contains(host), url.path == "/start",
              let value = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first(where: { $0.name == "hours" })?.value,
              let hours = Int(value), allowedHours.contains(hours) else { return nil }
        return hours
    }
}
