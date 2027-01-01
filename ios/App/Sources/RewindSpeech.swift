import AVFoundation
import Foundation
import Speech
import RewindASR

struct RewindText: Codable, Sendable {
    let language: String
    let text: String?
    var replacing: Bool? = nil
    var failed: Bool? = nil
    var finalizedAt: Date? = nil
}

enum RewindSpeech {
    enum Engine: String, Sendable {
        case speech = "Apple SpeechTranscriber"
        case dictation = "Apple DictationTranscriber"
        case tiny = "TinyASR"
        case legacy = "Apple SFSpeechRecognizer"
    }

    struct Plan: Sendable {
        let state: State
        let engine: Engine?
        let locale: Locale

        init(_ state: State, _ engine: Engine?, _ locale: Locale) {
            self.state = state
            self.engine = engine
            self.locale = locale
        }
    }

    enum State: Error, Sendable, Equatable {
        case checking, unavailable, unsupported, install, downloading, ready, failed, cooling, permission, denied, restricted
        var label: String {
            switch self {
            case .permission: String(localized: "Allow speech recognition to transcribe on this device.")
            case .denied: String(localized: "Speech recognition is off. Allow it in Settings to transcribe offline.")
            case .restricted: String(localized: "Speech recognition is restricted on this device.")
            case .checking: String(localized: "Checking on-device speech…")
            case .unavailable: String(localized: "On-device transcription is unavailable on this device or system. Audio stays here.")
            case .unsupported: String(localized: "Choose a supported language. Audio stays here.")
            case .install: String(localized: "Install the speech model to transcribe offline.")
            case .downloading: String(localized: "Installing speech model…")
            case .ready: String(localized: "Ready to transcribe offline")
            case .failed: String(localized: "Installation failed. Check your network and storage, then try again.")
            case .cooling: String(localized: "Transcription paused until this device cools down.")
            }
        }
    }

    static func languages() async -> [String] {
        var locales: [Locale]
        if #available(iOS 26.0, macCatalyst 26.0, *) {
            locales = await DictationTranscriber.supportedLocales
            if SpeechTranscriber.isAvailable { locales += await SpeechTranscriber.supportedLocales }
        } else {
            locales = Array(SFSpeechRecognizer.supportedLocales())
        }
        return Set(TinySpeech.addingLanguages(to: locales.map { $0.identifier(.bcp47) })).sorted {
            name($0).localizedStandardCompare(name($1)) == .orderedAscending
        }
    }

    static func name(_ language: String) -> String {
        Locale.current.localizedString(forIdentifier: language) ?? language
    }

    static func requestPermission() async {
        guard SFSpeechRecognizer.authorizationStatus() == .notDetermined else { return }
        await withCheckedContinuation { (resume: CheckedContinuation<Void, Never>) in
            SFSpeechRecognizer.requestAuthorization { _ in resume.resume() }
        }
    }

    static func plan(_ language: String, install: Bool = false) async -> Plan {
        let requested = Locale(identifier: language)
        if #available(iOS 26.0, macCatalyst 26.0, *) {
            var candidates = [(Engine, Locale, any SpeechModule)]()
            if SpeechTranscriber.isAvailable, let locale = await SpeechTranscriber.supportedLocale(equivalentTo: requested) {
                candidates.append((.speech, locale, SpeechTranscriber(locale: locale, preset: .transcription)))
            }
            if let locale = await DictationTranscriber.supportedLocale(equivalentTo: requested) {
                candidates.append((.dictation, locale, DictationTranscriber(locale: locale, preset: .longDictation)))
            }
            var download: (Plan, any SpeechModule)?
            for (engine, locale, module) in candidates {
                switch await AssetInventory.status(forModules: [module]) {
                case .installed: return Plan(.ready, engine, locale)
                case .supported:
                    if download == nil { download = (Plan(.install, engine, locale), module) }
                case .downloading: download = (Plan(.downloading, engine, locale), module)
                default: continue
                }
            }
            if await TinySpeech.shared.installed(language) { return Plan(.ready, .tiny, requested) }
            guard let (choice, module) = download else { return await legacyPlan(language, install: install) }
            guard install, choice.state == .install else { return choice }
            do {
                if let request = try await AssetInventory.assetInstallationRequest(supporting: [module]) {
                    try Task.checkCancellation()
                    try await request.downloadAndInstall()
                }
                return await plan(language)
            } catch { return Plan(.failed, choice.engine, choice.locale) }
        }
        return await legacyPlan(language, install: install)
    }

    private static func legacyPlan(_ language: String, install: Bool) async -> Plan {
        let requested = Locale(identifier: language)
        guard let recognizer = SFSpeechRecognizer(locale: requested),
              recognizer.supportsOnDeviceRecognition else { return await tinyPlan(language, install: install) }
        let state: State
        switch SFSpeechRecognizer.authorizationStatus() {
        case .notDetermined: state = .permission
        case .denied: state = .denied
        case .restricted: state = .restricted
        case .authorized: state = recognizer.isAvailable ? .ready : .unavailable
        @unknown default: state = .unavailable
        }
        if state != .ready && state != .restricted && TinySpeech.supports(language) {
            if state != .permission { return await tinyPlan(language, install: install) }
            if await TinySpeech.shared.installed(language) { return Plan(.ready, .tiny, requested) }
        }
        return Plan(state, .legacy, recognizer.locale)
    }

    static func tinyPlan(_ language: String, install: Bool) async -> Plan {
        let locale = Locale(identifier: language)
        guard TinySpeech.supports(language) else { return Plan(.unsupported, nil, locale) }
        if await TinySpeech.shared.installed(language) { return Plan(.ready, .tiny, locale) }
        guard install else { return Plan(.install, .tiny, locale) }
        do {
            try await TinySpeech.shared.install(language)
            return Plan(.ready, .tiny, locale)
        } catch { return Plan(.failed, .tiny, locale) }
    }

    static func state(_ language: String, install: Bool = false) async -> State {
        await plan(language, install: install).state
    }

    static func recognize(_ file: URL, language: String) async throws -> RewindText {
        let choice = await plan(language)
        try Task.checkCancellation()
        guard choice.state == .ready, let engine = choice.engine else { throw choice.state }
        let locale = choice.locale
        if engine == .tiny {
            let lines = try await TinySpeech.shared.transcribe(file, language: language)
            let text = lines.map { $0.text }.joined(separator: "\n")
            return RewindText(language: language, text: text.isEmpty ? nil : text)
        }
        if engine == .legacy { return try await OfflineSpeechRequest().run(file, locale: locale) }
        guard #available(iOS 26.0, macCatalyst 26.0, *) else { throw State.unavailable }
        if engine == .speech {
            return try await analyze(file, locale: locale, module: SpeechTranscriber(locale: locale, preset: .transcription)) { $0.text }
        }
        return try await analyze(file, locale: locale, module: DictationTranscriber(locale: locale, preset: .longDictation)) { $0.text }
    }

    @available(iOS 26.0, macCatalyst 26.0, *)
    private static func analyze<M: SpeechModule>(_ file: URL, locale: Locale, module: M,
                                                  content: @escaping @Sendable (M.Result) -> AttributedString) async throws -> RewindText {
        try Task.checkCancellation()
        let analyzer = SpeechAnalyzer(modules: [module], options: .init(priority: .utility, modelRetention: .lingering))
        let languageID = locale.identifier(.bcp47)
        let results = Task {
            var text = ""
            var incomplete = false
            do {
                for try await result in module.results where result.isFinal {
                    try Task.checkCancellation()
                    text += String(content(result).characters)
                }
            } catch {
                incomplete = true
            }
            return RewindText(language: languageID, text: text.trimmingCharacters(in: .whitespacesAndNewlines),
                              failed: incomplete ? true : nil)
        }
        return try await withTaskCancellationHandler {
            do {
                try Task.checkCancellation()
                guard let last = try await analyzer.analyzeSequence(from: AVAudioFile(forReading: file)) else {
                    throw CocoaError(.fileReadCorruptFile)
                }
                try await analyzer.finalizeAndFinish(through: last)
                let result = await results.value
                try Task.checkCancellation()
                return result
            } catch {
                results.cancel()
                await analyzer.cancelAndFinishNow()
                let partial = await results.value
                try Task.checkCancellation()
                guard let text = partial.text, !text.isEmpty else { throw error }
                return RewindText(language: languageID, text: text, failed: true)
            }
        } onCancel: {
            results.cancel()
            Task { await analyzer.cancelAndFinishNow() }
        }
    }
}

@MainActor private final class OfflineSpeechRequest {
    private var recognizer: SFSpeechRecognizer?
    private var task: SFSpeechRecognitionTask?
    private var timeout: Task<Void, Never>?
    private var completion: CheckedContinuation<RewindText, Error>?

    func run(_ file: URL, locale: Locale) async throws -> RewindText {
        guard file.isFileURL, SFSpeechRecognizer.authorizationStatus() == .authorized,
              let recognizer = SFSpeechRecognizer(locale: locale),
              recognizer.isAvailable, recognizer.supportsOnDeviceRecognition else { throw RewindSpeech.State.unavailable }
        self.recognizer = recognizer
        let language = locale.identifier(.bcp47)
        return try await withTaskCancellationHandler {
            try Task.checkCancellation()
            return try await withCheckedThrowingContinuation { resume in
                completion = resume
                let request = SFSpeechURLRecognitionRequest(url: file)
                request.requiresOnDeviceRecognition = true
                request.shouldReportPartialResults = false
                task = recognizer.recognitionTask(with: request) { [weak self] result, error in
                    let final = result?.isFinal == true ? result?.bestTranscription.formattedString : nil
                    guard final != nil || error != nil else { return }
                    Task { @MainActor in
                        if let final {
                            self?.finish(.success(RewindText(language: language, text: final)))
                        } else {
                            self?.finish(.failure(CocoaError(.fileReadUnknown)))
                        }
                    }
                }
                timeout = Task { [weak self] in
                    do { try await Task.sleep(for: .seconds(90)) } catch { return }
                    self?.finish(.failure(URLError(.timedOut)))
                }
            }
        } onCancel: {
            Task { @MainActor in self.finish(.failure(CancellationError())) }
        }
    }

    private func finish(_ result: Result<RewindText, Error>) {
        guard let completion else { return }
        self.completion = nil
        timeout?.cancel()
        task?.cancel()
        task = nil
        recognizer = nil
        completion.resume(with: result)
    }
}
