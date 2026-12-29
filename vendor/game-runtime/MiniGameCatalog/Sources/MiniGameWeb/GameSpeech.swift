import AVFoundation
import Foundation

struct GameSpeechRequest {
    let text: String
    let language: String
    let gender: String
    let rate: Float
    let pitch: Float

    init?(_ parameters: [String: Any]) {
        guard let text = parameters["text"] as? String, text.utf16.count <= 512,
              !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let lang = parameters["lang"] as? String,
              lang.wholeMatch(of: /[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8}){0,3}/) != nil,
              let gender = parameters["gender"] as? String, ["any", "male", "female"].contains(gender),
              let rate = parameters["rate"] as? NSNumber, CFGetTypeID(rate) != CFBooleanGetTypeID(),
              let pitch = parameters["pitch"] as? NSNumber, CFGetTypeID(pitch) != CFBooleanGetTypeID(),
              (0.5...2).contains(rate.floatValue), (0.5...2).contains(pitch.floatValue) else { return nil }
        self.text = text
        self.language = lang.lowercased()
        self.gender = gender
        self.rate = rate.floatValue
        self.pitch = pitch.floatValue
    }

    func rank(_ tag: String, gender candidate: AVSpeechSynthesisVoiceGender) -> Int? {
        let code = tag.lowercased().replacingOccurrences(of: "_", with: "-")
        guard code.split(separator: "-").first == language.split(separator: "-").first else { return nil }
        let matches = (candidate == .female && gender == "female") || (candidate == .male && gender == "male")
        return (code == language ? 8 : 0) + (matches ? 4 : 0)
    }
}

@MainActor final class GameSpeech: NSObject, AVSpeechSynthesizerDelegate {
    typealias Completion = @MainActor (String?) -> Void
    private let synthesizer = AVSpeechSynthesizer()
    private var active: AVSpeechUtterance?
    private var completion: Completion?

    override init() {
        super.init()
        synthesizer.delegate = self
        #if os(iOS)
        synthesizer.usesApplicationAudioSession = false
        #endif
    }

    func speak(_ request: GameSpeechRequest, completion: @escaping Completion) {
        guard active == nil else { return completion("busy") }
        let voices = AVSpeechSynthesisVoice.speechVoices().compactMap { voice -> (AVSpeechSynthesisVoice, Int)? in
            if #available(iOS 17, macOS 14, *), !voice.voiceTraits.intersection([.isPersonalVoice, .isNoveltyVoice]).isEmpty {
                return nil
            }
            guard let rank = request.rank(voice.language, gender: voice.gender) else { return nil }
            return (voice, rank + voice.quality.rawValue)
        }
        guard let voice = voices.max(by: { $0.1 < $1.1 })?.0 else { return completion("unavailable") }
        let utterance = AVSpeechUtterance(string: request.text)
        utterance.voice = voice
        utterance.rate = min(AVSpeechUtteranceMaximumSpeechRate, max(AVSpeechUtteranceMinimumSpeechRate,
                                                                    AVSpeechUtteranceDefaultSpeechRate * request.rate))
        utterance.pitchMultiplier = request.pitch
        self.completion = completion
        active = utterance
        synthesizer.speak(utterance)
    }

    func stop() {
        guard let active else { return }
        synthesizer.stopSpeaking(at: .immediate)
        finish(ObjectIdentifier(active), error: "cancelled")
    }

    private func finish(_ id: ObjectIdentifier, error: String?) {
        guard let current = active, ObjectIdentifier(current) == id else { return }
        let callback = completion
        active = nil
        completion = nil
        callback?(error)
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
        let id = ObjectIdentifier(utterance)
        Task { @MainActor [weak self] in self?.finish(id, error: nil) }
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) {
        let id = ObjectIdentifier(utterance)
        Task { @MainActor [weak self] in self?.finish(id, error: "cancelled") }
    }
}
