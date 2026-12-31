import AVFoundation
import Speech

enum RewindSpeech {
    static func handle(_ body: [String: Any]) async -> HTTPResponse {
        do {
            let operation = body["operation"] as? String
            var languages = [String]()
            var installed = Set<String>()
            if #available(macOS 26.0, *), SpeechTranscriber.isAvailable {
                languages = await SpeechTranscriber.supportedLocales.map { $0.identifier(.bcp47) }
                installed = Set(await SpeechTranscriber.installedLocales.map { $0.identifier(.bcp47) })
            }
            let supported = TinySpeech.addingLanguages(to: languages)
            if operation == "languages" {
                var options = [[String: Any]]()
                for name in supported {
                    let ready = installed.contains(name) ? true : await TinySpeech.shared.installed(name)
                    options.append(["locale": name, "installed": ready])
                }
                return HTTPResponse(status: 200, body: [
                    "state": options.isEmpty ? "unsupported" : "ready", "languages": options
                ])
            }
            guard let name = body["locale"] as? String else { throw RewindFiles.Failure.invalid }
            if !languages.contains(name) {
                return try await tiny(body, operation: operation, language: name)
            }
            if !installed.contains(name), await TinySpeech.shared.installed(name) {
                return try await tiny(body, operation: operation, language: name)
            }
            guard #available(macOS 26.0, *) else { return HTTPResponse(status: 200, body: ["state": "unsupported"]) }
            let locale = Locale(identifier: name)
            let module = SpeechTranscriber(locale: locale, preset: .transcription)
            if operation == "install", let request = try await AssetInventory.assetInstallationRequest(supporting: [module]) {
                try await request.downloadAndInstall()
            }
            guard await AssetInventory.status(forModules: [module]) == .installed else {
                return HTTPResponse(status: 200, body: ["state": "missing"])
            }
            if operation == "install" { return HTTPResponse(status: 200, body: ["state": "ready"]) }
            guard operation == "transcribe", let path = body["part"] as? String else { throw RewindFiles.Failure.invalid }
            let file = try AVAudioFile(forReading: RewindFiles.audio(path))
            let analyzer = SpeechAnalyzer(modules: [module])
            try await analyzer.start(inputAudioFile: file, finishAfterFile: true)
            var lines = [[String: Any]]()
            for try await result in module.results where result.isFinal {
                let text = String(result.text.characters).trimmingCharacters(in: .whitespacesAndNewlines)
                if text.isEmpty { continue }
                let start = result.range.start.seconds
                let end = result.range.end.seconds
                guard start.isFinite, end.isFinite, abs(start) < 3600, abs(end) < 3600 else { throw RewindFiles.Failure.invalid }
                lines.append(["startMs": Int(start * 1000), "endMs": Int(end * 1000), "text": text])
            }
            return HTTPResponse(status: 200, body: ["state": "ready", "lines": lines])
        } catch {
            return HTTPResponse(status: 200, body: ["state": "failed"])
        }
    }

    private static func tiny(_ body: [String: Any], operation: String?, language: String) async throws -> HTTPResponse {
        guard TinySpeech.supports(language) else { return HTTPResponse(status: 200, body: ["state": "unsupported"]) }
        if operation == "install" {
            try await TinySpeech.shared.install(language)
            return HTTPResponse(status: 200, body: ["state": "ready"])
        }
        guard operation == "transcribe", let path = body["part"] as? String else { throw RewindFiles.Failure.invalid }
        guard await TinySpeech.shared.installed(language) else {
            return HTTPResponse(status: 200, body: ["state": "missing"])
        }
        let text = try await TinySpeech.shared.transcribe(RewindFiles.audio(path), language: language)
        let lines = text.map { ["startMs": $0.startMs, "endMs": $0.endMs, "text": $0.text] as [String: Any] }
        return HTTPResponse(status: 200, body: ["state": "ready", "lines": lines])
    }
}
