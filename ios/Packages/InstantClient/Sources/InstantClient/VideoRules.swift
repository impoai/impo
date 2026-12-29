import Foundation

public enum VideoFiles {
    static let extensions: Set<String> = ["mp4", "m4v", "mov", "qt", "webm", "mkv", "avi", "wmv", "flv", "3gp", "3g2", "mpeg", "mpg", "ogv"]
    static let sourceExtensions: Set<String> = ["ts", "tsx", "mts", "cts"]

    public static func isVideo(name: String, mediaType: String) -> Bool {
        let type = mediaType.split(separator: ";", omittingEmptySubsequences: false)[0].trimmingCharacters(in: .whitespaces).lowercased()
        let suffix = (name as NSString).pathExtension.lowercased()
        if type.hasPrefix("video/") { return !sourceExtensions.contains(suffix) }
        return (type.isEmpty || type == "application/octet-stream") && extensions.contains(suffix)
    }
}

/// The send copy of a video (contracts/attachments.md, Videos): what the phone makes from a library or camera video
/// before it uploads, and how a video message is labelled.
public enum VideoSendRules {
    public static let maxLongSide = 1280
    public static let maxFrameRate = 30
    /// The video bitrate of the send copy, or the source's own when that is lower.
    public static let maxVideoBitrate = 2_000_000
    /// A source that reports an implausibly low bitrate still gets this much.
    public static let minimumVideoBitrate = 250_000
    public static let audioBitrate = 128_000
    public static let audioChannels = 2
    public static let audioSampleRate = 44_100
    public static let mediaType = "video/mp4"
    /// The upload limit of a `video/*` file after compression, that size included; every other file stays at 10 MiB.
    /// No length limits a video.
    public static let maxFileBytes = 200 * 1024 * 1024
    public static let maxOtherFileBytes = 10 * 1024 * 1024

    public struct Size: Equatable, Sendable {
        public let width: Int
        public let height: Int
        public init(width: Int, height: Int) { self.width = width; self.height = height }
    }

    /// The size a message about the limit shows, in MB (MiB) rounded up to a tenth, so a video over 200 MB never reads
    /// as 200 MB.
    public static func megabytes(_ bytes: Int) -> Double { (Double(max(0, bytes)) / 1_048_576 * 10).rounded(.up) / 10 }

    /// The size a send copy would reach when `written` bytes hold `fraction` of the video; never less than `written`.
    public static func expectedBytes(written: Int, fraction: Double) -> Int {
        guard fraction.isFinite, fraction > 0, fraction < 1 else { return written }
        return max(written, Int(min(Double(written) / fraction, 1e15)))
    }

    /// Whether a media type, without parameters and ignoring case, is a video.
    public static func isVideo(mediaType: String) -> Bool {
        mediaType.split(separator: ";", omittingEmptySubsequences: false)[0].trimmingCharacters(in: .whitespaces).lowercased().hasPrefix("video/")
    }

    /// The upload limit for a media type.
    public static func maxUploadBytes(mediaType: String) -> Int { isVideo(mediaType: mediaType) ? maxFileBytes : maxOtherFileBytes }

    /// The size a track shows at: its natural size through its preferred transform `(a, b, c, d)`, so a portrait video
    /// recorded with a quarter turn is taller than wide.
    public static func upright(width: Double, height: Double, a: Double, b: Double, c: Double, d: Double) -> Size {
        Size(width: max(1, Int((abs(a) * width + abs(c) * height).rounded())), height: max(1, Int((abs(b) * width + abs(d) * height).rounded())))
    }

    /// The send copy's frame size: the long side at most 1280 px, never enlarged, the shape kept, each side even (H.264
    /// 4:2:0) and at least 2 px.
    public static func target(_ upright: Size) -> Size {
        let long = max(1, upright.width, upright.height)
        func side(_ value: Int) -> Int {
            let scaled = long > maxLongSide ? value * maxLongSide / long : value
            return max(2, scaled - scaled % 2)
        }
        return Size(width: side(upright.width), height: side(upright.height))
    }

    /// The send copy's video bitrate: 2 Mbps, or the source track's estimated rate when that is lower. An unknown rate
    /// gets 2 Mbps.
    public static func videoBitrate(source: Double?) -> Int {
        guard let source, source.isFinite, source > 0 else { return maxVideoBitrate }
        return min(maxVideoBitrate, max(minimumVideoBitrate, Int(source.rounded())))
    }

    /// The send copy's frame rate: the source's, rounded, at most 30; an unknown rate gets 30.
    public static func frameRate(source: Double) -> Int {
        guard source.isFinite, source > 0 else { return maxFrameRate }
        return min(maxFrameRate, max(1, Int(source.rounded())))
    }

    /// The duration on a video bubble: `m:ss`, or `h:mm:ss` from an hour, rounded to the nearest second and at least
    /// one second for any video.
    public static func durationLabel(milliseconds: Int) -> String {
        let seconds = milliseconds <= 0 ? 0 : max(1, (milliseconds + 500) / 1000)
        let hours = seconds / 3600, minutes = seconds / 60 % 60, rest = seconds % 60
        let two = { (value: Int) in value < 10 ? "0\(value)" : "\(value)" }
        return hours > 0 ? "\(hours):\(two(minutes)):\(two(rest))" : "\(seconds / 60):\(two(rest))"
    }

    /// The send copy's file name, `Video-<8 hex>.mp4`.
    public static func fileName(random: String = UUID().uuidString) -> String {
        "Video-\(random.replacingOccurrences(of: "-", with: "").prefix(8)).mp4"
    }
}
