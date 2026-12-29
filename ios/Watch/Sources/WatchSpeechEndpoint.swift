import Foundation

struct WatchSpeechEndpoint {
    enum Outcome: Equatable { case listening, finished, nothingHeard }

    static let maximumSeconds: TimeInterval = 60
    static let sampleSeconds: TimeInterval = 0.05
    static let startCueSeconds: TimeInterval = 0.4
    static let silentStartSeconds: TimeInterval = 5
    static let pauseSeconds: TimeInterval = 1.2
    static let openingPauseSeconds: TimeInterval = 2
    private static let openingSpeechSeconds: TimeInterval = 1
    private static let minimumSpeechSeconds: TimeInterval = 0.2
    private static let noiseWindowSeconds: TimeInterval = 5
    private static let speechAboveNoise = 10.0
    private static let thresholds = -48.0 ... -22.0

    private struct Sample { let time: TimeInterval; let duration: TimeInterval; let level: Double }
    private var samples: [Sample] = []
    private var latest: TimeInterval = 0
    private(set) var threshold = Self.thresholds.lowerBound
    private(set) var speechSeconds: TimeInterval = 0

    mutating func add(level: Double, at time: TimeInterval) -> Outcome {
        guard time > latest else { return .listening }
        let duration = min(time - latest, Self.sampleSeconds * 4)
        latest = time
        guard time > Self.startCueSeconds else { return .listening }
        samples.append(Sample(time: time, duration: duration, level: level.isFinite ? max(level, -160) : -160))

        let recent = samples.lazy.filter { $0.time > time - Self.noiseWindowSeconds }.map(\.level).sorted()
        let noise = recent[recent.count / 10]
        threshold = min(max(noise + Self.speechAboveNoise, Self.thresholds.lowerBound), Self.thresholds.upperBound)

        let speech = samples.filter { $0.level >= threshold }
        speechSeconds = speech.reduce(0) { $0 + $1.duration }
        let quiet = time - (speech.last?.time ?? 0)
        if speechSeconds < Self.minimumSpeechSeconds {
            return time >= Self.silentStartSeconds && quiet >= 1 ? .nothingHeard : .listening
        }
        return quiet >= (speechSeconds < Self.openingSpeechSeconds ? Self.openingPauseSeconds : Self.pauseSeconds)
            ? .finished : .listening
    }
}
